package org.jetbrains.tinygoplugin.configuration

import com.goide.project.GoModuleSettings
import com.goide.sdk.GoSdk
import com.goide.sdk.GoSdkService
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.util.xmlb.XmlSerializerUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.tinygoplugin.sdk.TinyGoSdk
import org.jetbrains.tinygoplugin.sdk.computeVersion
import org.jetbrains.tinygoplugin.sdk.nullSdk
import org.jetbrains.tinygoplugin.sdk.unknownVersion
import org.jetbrains.tinygoplugin.services.TinyGoServiceScope
import org.jetbrains.tinygoplugin.services.resetGoFlags
import org.jetbrains.tinygoplugin.services.scheduleExtractTinyGoSettings

interface UserConfiguration {
    var sdk: TinyGoSdk
    var cachedGoRoot: GoSdk
    val cachedGoRootTinyGoVersion: String
}

data class CachedGoRootStorage(
    var sdkUrl: String = "",
    var tinyGoVersion: String = "",
)

internal interface UserConfigurationStorage {
    var sdkStorage: TinyGoSdkStorage
    var cachedGoRootStorage: CachedGoRootStorage
}

internal data class UserConfigurationStorageImpl(
    override var sdkStorage: TinyGoSdkStorage =
        TinyGoSdkStorage(
            "",
            unknownVersion,
        ),
    override var cachedGoRootStorage: CachedGoRootStorage = CachedGoRootStorage(),
) : UserConfigurationStorage

internal fun TinyGoSdk.toStorage(): TinyGoSdkStorage = TinyGoSdkStorage(this.homeUrl, this.sdkVersion)

internal fun TinyGoSdkStorage.toImpl(): TinyGoSdk {
    val homeUrl = sdkUrl.ifEmpty { null }
    return TinyGoSdk(homeUrl, this.version)
}

internal fun GoSdk.toStorage(): CachedGoRootStorage = CachedGoRootStorage(this.homeUrl)

internal fun CachedGoRootStorage.toImpl(): GoSdk {
    val homeUrl = sdkUrl.ifEmpty { null }
    return GoSdk.fromUrl(homeUrl)
}

internal class UserConfigurationStorageWrapper :
    UserConfigurationStorage,
    UserConfiguration {
    internal fun updateState() {
        tinyGoSdk = state.sdkStorage.toImpl()
        tinyGoCachedGoRoot = state.cachedGoRootStorage.toImpl()
    }

    private var tinyGoSdk: TinyGoSdk = nullSdk
    private var tinyGoCachedGoRoot: GoSdk = GoSdk.NULL
    var state: UserConfigurationStorageImpl = UserConfigurationStorageImpl()

    override var sdk: TinyGoSdk
        get() = tinyGoSdk
        set(value) {
            tinyGoSdk = value
            state.sdkStorage = value.toStorage()
        }
    override var sdkStorage: TinyGoSdkStorage
        get() = state.sdkStorage
        set(value) {
            state.sdkStorage = value
            tinyGoSdk = state.sdkStorage.toImpl()
        }

    override val cachedGoRootTinyGoVersion: String
        get() = state.cachedGoRootStorage.tinyGoVersion

    override var cachedGoRoot: GoSdk
        get() = tinyGoCachedGoRoot
        set(value) {
            tinyGoCachedGoRoot = value
            val version = if (value == GoSdk.NULL) "" else tinyGoSdk.sdkVersion.toString()
            state.cachedGoRootStorage = CachedGoRootStorage(value.homeUrl, version)
        }
    override var cachedGoRootStorage: CachedGoRootStorage
        get() = state.cachedGoRootStorage
        set(value) {
            state.cachedGoRootStorage = value
            tinyGoCachedGoRoot = state.cachedGoRootStorage.toImpl()
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is UserConfigurationStorageWrapper) return false
        return state == other.state
    }

    fun copy(): UserConfigurationStorageWrapper {
        val result = UserConfigurationStorageWrapper()
        result.state =
            UserConfigurationStorageImpl(
                sdkStorage = sdkStorage.copy(),
                cachedGoRootStorage = cachedGoRootStorage.copy(),
            )
        result.tinyGoSdk = tinyGoSdk
        result.tinyGoCachedGoRoot = tinyGoCachedGoRoot
        return result
    }

    override fun hashCode(): Int = state.hashCode()
}

@State(name = "TinyGoPluginUserConfig", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
@Service(Service.Level.PROJECT)
internal class UserConfigurationImpl(
    private val project: Project,
) : PersistentStateComponent<UserConfigurationStorageImpl> {
    var myState = UserConfigurationStorageWrapper()

    override fun getState(): UserConfigurationStorageImpl = myState.state

    override fun loadState(state: UserConfigurationStorageImpl) {
        XmlSerializerUtil.copyBean(state, this.myState.state)
        this.myState.updateState()
        TinyGoServiceScope.getScope(project).launch(Dispatchers.IO) {
            val sdkListService = service<TinyGoSdkList>()
            val allSdks = sdkListService.loadedSdks.toList()
            val validSdks = mutableListOf<TinyGoSdk>()
            for (sdk in allSdks) {
                if (sdk.refreshValidity()) {
                    sdk.computeVersion(project)
                    validSdks.add(sdk)
                }
            }
            val currentSdk = myState.sdk
            if (currentSdk.refreshValidity()) {
                if (currentSdk.computeVersion(project)) {
                    myState.sdk = currentSdk
                }
                if (validSdks.none { it.homeUrl == currentSdk.homeUrl }) {
                    validSdks.add(currentSdk)
                }
            }
            sdkListService.retainOnly(validSdks)
            val (needsSync, needsResetToGo) =
                readAction {
                    if (project.isDisposed) return@readAction false to false
                    val config = project.tinyGoConfiguration()
                    if (!config.enabled) {
                        val hasStaleTinyGoFlags =
                            ModuleManager.getInstance(project).modules.any { module ->
                                GoModuleSettings
                                    .getInstance(module)
                                    .buildTargetSettings
                                    .customFlags
                                    .contains("tinygo")
                            }
                        return@readAction false to hasStaleTinyGoFlags
                    }
                    val goSdk = project.service<GoSdkService>().getSdk(null)
                    val goVersion = goSdk.version
                    if (goSdk == GoSdk.NULL || goVersion == null) {
                        false to false
                    } else {
                        val cachedValid = config.cachedGoRoot != GoSdk.NULL && config.cachedGoRoot.srcDir != null
                        val mismatch =
                            !cachedValid ||
                                config.cachedGoRoot.version != goVersion ||
                                config.cachedGoRootTinyGoVersion != config.sdk.sdkVersion.toString()
                        mismatch to false
                    }
                }
            if (needsResetToGo) {
                withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
                    if (!project.isDisposed) {
                        val resetConfig = project.tinyGoConfiguration()
                        resetConfig.goOS = ""
                        resetConfig.goArch = ""
                        resetConfig.goTags = ""
                        resetConfig.cachedGoRoot = GoSdk.NULL
                        resetConfig.saveState(project)
                        resetGoFlags(project)
                        sendReloadLibrariesSignal(project)
                    }
                }
            } else if (needsSync) {
                scheduleExtractTinyGoSettings(project)
            }
        }
    }
}
