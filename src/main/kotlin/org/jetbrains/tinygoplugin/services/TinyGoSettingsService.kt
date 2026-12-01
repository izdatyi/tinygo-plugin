package org.jetbrains.tinygoplugin.services

import com.goide.project.GoModuleSettings
import com.goide.sdk.GoSdk
import com.goide.sdk.GoSdkService
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.util.Disposer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.tinygoplugin.configuration.ConfigurationWithHistory
import org.jetbrains.tinygoplugin.configuration.GarbageCollector
import org.jetbrains.tinygoplugin.configuration.Scheduler
import org.jetbrains.tinygoplugin.configuration.TinyGoConfiguration
import org.jetbrains.tinygoplugin.configuration.sendReloadLibrariesSignal
import org.jetbrains.tinygoplugin.configuration.tinyGoConfiguration
import org.jetbrains.tinygoplugin.sdk.TinyGoDownloadSdkService
import org.jetbrains.tinygoplugin.sdk.TinyGoDownloadingSdk
import org.jetbrains.tinygoplugin.sdk.TinyGoSdk
import org.jetbrains.tinygoplugin.ui.ConfigurationProvider
import org.jetbrains.tinygoplugin.ui.TinyGoPropertiesWrapper
import org.jetbrains.tinygoplugin.ui.generateSettingsPanel

class TinyGoConfigurationWithTagUpdate(
    internal val settings: TinyGoConfiguration,
    private val project: Project,
    private val callback: () -> Unit,
) : TinyGoConfiguration by settings {
    constructor(project: Project, callback: () -> Unit) :
        this(ConfigurationWithHistory(project, maintainPredefinedTargets = true), project, callback)

    override var sdk: TinyGoSdk
        get() = settings.sdk
        set(value) {
            val newSdk = if (value is TinyGoDownloadingSdk && value.isDownloaded) value.toLocalTinyGoSdk() else value
            if (settings.sdk != newSdk) {
                val downloaded = settings.sdk is TinyGoDownloadingSdk && newSdk !is TinyGoDownloadingSdk
                settings.sdk = newSdk
                if (downloaded) {
                    sendReloadLibrariesSignal(project)
                }
                if (newSdk is TinyGoDownloadingSdk) {
                    replaceWhenDownloaded(newSdk)
                }
                callback()
            }
        }

    private fun replaceWhenDownloaded(downloadingSdk: TinyGoDownloadingSdk) {
        TinyGoServiceScope.getScope(project).launch {
            val downloadedSdk = service<TinyGoDownloadSdkService>().awaitDownloadedSdk(downloadingSdk)
            withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
                if (settings.sdk === downloadingSdk) {
                    sdk = downloadedSdk
                }
            }
        }
    }

    override var targetPlatform: String
        get() = settings.targetPlatform
        set(value) {
            if (settings.targetPlatform != value) {
                settings.targetPlatform = value
                if (value.isNotEmpty()) {
                    settings.gc = GarbageCollector.AUTO_DETECT
                    settings.scheduler = Scheduler.AUTO_DETECT
                    callback()
                }
            }
        }

    override var gc: GarbageCollector
        get() = settings.gc
        set(value) {
            if (settings.gc != value) {
                settings.gc = value
                callback()
            }
        }

    override var scheduler: Scheduler
        get() = settings.scheduler
        set(value) {
            if (settings.scheduler != value) {
                settings.scheduler = value
                callback()
            }
        }

    suspend fun updateFromTinyGoInfo(output: String) {
        settings.extractTinyGoInfo(output)
    }

    private fun goSettings(project: Project): GoModuleSettings? =
        ModuleManager.getInstance(project).modules.firstNotNullOfOrNull {
            GoModuleSettings.getInstance(it)
        }

    override fun modified(project: Project): Boolean {
        val moduleSettings = goSettings(project)
        if (moduleSettings != null) {
            val buildSettings = moduleSettings.buildTargetSettings
            if (settings.enabled) {
                val expectedTags =
                    settings.goTags
                        .split(' ')
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                val currentTags =
                    buildSettings.customFlags
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                if (settings.goArch != buildSettings.arch ||
                    settings.goOS != buildSettings.os ||
                    expectedTags != currentTags
                ) {
                    return true
                }
            } else {
                val hasSavedFlags =
                    settings.goOS.isNotEmpty() ||
                        settings.goArch.isNotEmpty() ||
                        settings.goTags.isNotEmpty()
                if (buildSettings.customFlags.contains("tinygo") || hasSavedFlags) {
                    return true
                }
            }
        }
        return settings.modified(project)
    }
}

class TinyGoSettingsService(
    private val project: Project,
) : BoundConfigurable("TinyGo"),
    ConfigurationProvider<TinyGoConfiguration> {
    // local copy of the settings
    override var tinyGoSettings: TinyGoConfiguration =
        TinyGoConfigurationWithTagUpdate(project) { }

    private val propertiesWrapper = TinyGoPropertiesWrapper(this)

    override fun isModified(): Boolean = tinyGoSettings.modified(project)

    override fun apply() {
        super.apply()
        thisLogger().warn("Apply called")
        val oldConfiguration = project.tinyGoConfiguration()
        val oldGoOS = oldConfiguration.goOS
        val oldGoArch = oldConfiguration.goArch
        val oldGoTags = oldConfiguration.goTags
        val downloadingSdk = tinyGoSettings.sdk as? TinyGoDownloadingSdk

        if (!tinyGoSettings.enabled) {
            tinyGoSettings.goOS = ""
            tinyGoSettings.goArch = ""
            tinyGoSettings.goTags = ""
            tinyGoSettings.cachedGoRoot = GoSdk.NULL
            resetGoFlags(project)
            tinyGoSettings.saveState(project)
            sendReloadLibrariesSignal(project)
            return
        }

        updateTinyGoRunConfigurations()
        val extractionNeeded = isExtractionNeeded(oldConfiguration, downloadingSdk)
        if (!extractionNeeded) {
            propagateGoFlags()
        }
        tinyGoSettings.saveState(project)
        if (downloadingSdk != null) {
            extractTinyGoSettings(project, project.tinyGoConfiguration().also { it.sdk = downloadingSdk })
        } else if (extractionNeeded) {
            scheduleExtractTinyGoSettings(project)
        } else if (
            oldGoOS != tinyGoSettings.goOS ||
            oldGoArch != tinyGoSettings.goArch ||
            oldGoTags != tinyGoSettings.goTags
        ) {
            sendReloadLibrariesSignal(project)
        }
    }

    private fun isExtractionNeeded(
        oldConfiguration: TinyGoConfiguration,
        downloadingSdk: TinyGoDownloadingSdk?,
    ): Boolean {
        val currentGoVersion = project.service<GoSdkService>().getSdk(null).version
        val compilerChanged =
            downloadingSdk != null ||
                oldConfiguration.sdk != tinyGoSettings.sdk ||
                oldConfiguration.targetPlatform != tinyGoSettings.targetPlatform
        val optionsChanged =
            oldConfiguration.gc != tinyGoSettings.gc ||
                oldConfiguration.scheduler != tinyGoSettings.scheduler
        val cachedGoRootStale =
            tinyGoSettings.cachedGoRoot == GoSdk.NULL ||
                tinyGoSettings.cachedGoRoot.version != currentGoVersion ||
                tinyGoSettings.cachedGoRootTinyGoVersion != tinyGoSettings.sdk.sdkVersion.toString()
        return compilerChanged || optionsChanged || cachedGoRootStale
    }

    override fun createPanel(): DialogPanel {
        val extractor = project.service<TinyGoInfoExtractor>()
        var panelDisposed = false
        val refreshCallback: () -> Unit = {
            if (!panelDisposed) {
                reset()
            }
        }
        extractor.onSettingsUpdatedEdt = refreshCallback
        Disposer.register(disposable!!) {
            panelDisposed = true
            if (extractor.onSettingsUpdatedEdt === refreshCallback) {
                extractor.onSettingsUpdatedEdt = null
            }
        }
        return generateSettingsPanel(project, propertiesWrapper, disposable!!)
    }

    override fun reset() {
        tinyGoSettings = TinyGoConfigurationWithTagUpdate(project) { }
        propertiesWrapper.reset()
        super.reset()
    }

    private fun propagateGoFlags() {
        propagateGoFlags(project, tinyGoSettings)
    }

    private fun updateTinyGoRunConfigurations() {
        updateTinyGoRunConfigurations(project, tinyGoSettings)
    }
}
