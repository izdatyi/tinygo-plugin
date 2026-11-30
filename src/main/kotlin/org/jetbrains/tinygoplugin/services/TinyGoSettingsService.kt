package org.jetbrains.tinygoplugin.services

import com.goide.project.GoModuleSettings
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.tinygoplugin.configuration.CachedGoRootInvalidator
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
        if (moduleSettings != null && settings.enabled) {
            val buildSettings = moduleSettings.buildTargetSettings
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
        TinyGoConfigurationWithTagUpdate(project, this::callExtractor)

    private val propertiesWrapper = TinyGoPropertiesWrapper(this)

    override fun isModified(): Boolean = tinyGoSettings.modified(project)

    override fun apply() {
        super.apply()
        thisLogger().warn("Apply called")
        val oldConfiguration = project.tinyGoConfiguration()
        val oldSdk = oldConfiguration.sdk
        val oldTarget = oldConfiguration.targetPlatform
        val oldGoOS = oldConfiguration.goOS
        val oldGoArch = oldConfiguration.goArch
        val oldGoTags = oldConfiguration.goTags

        if (!tinyGoSettings.enabled) {
            tinyGoSettings.targetPlatform = ""
            tinyGoSettings.goOS = ""
            tinyGoSettings.goArch = ""
            tinyGoSettings.goTags = ""
            tinyGoSettings.cachedGoRoot = com.goide.sdk.GoSdk.NULL
            resetGoFlags(project)
        } else {
            propagateGoFlags()
            updateTinyGoRunConfigurations()
        }
        tinyGoSettings.saveState(project)
        val sdkOrTargetChanged =
            oldSdk != tinyGoSettings.sdk ||
                oldTarget != tinyGoSettings.targetPlatform
        val flagsChanged =
            oldGoOS != tinyGoSettings.goOS ||
                oldGoArch != tinyGoSettings.goArch ||
                oldGoTags != tinyGoSettings.goTags
        if (sdkOrTargetChanged || flagsChanged) {
            sendReloadLibrariesSignal(project)
        }
        val downloadingSdk = tinyGoSettings.sdk as? TinyGoDownloadingSdk
        if (downloadingSdk != null) {
            extractTinyGoSettings(project, project.tinyGoConfiguration().also { it.sdk = downloadingSdk })
        }
    }

    override fun createPanel(): DialogPanel {
        if (tinyGoSettings.enabled && tinyGoSettings.targetPlatform.isNotEmpty()) {
            val osInvalid = tinyGoSettings.goOS.isEmpty() || tinyGoSettings.goOS == "default"
            val archInvalid = tinyGoSettings.goArch.isEmpty() || tinyGoSettings.goArch == "default"
            if (osInvalid || archInvalid) {
                callExtractor()
            }
        }
        return generateSettingsPanel(project, propertiesWrapper, disposable!!)
    }

    private fun callExtractor() {
        val extractionSettings = tinyGoSettings as TinyGoConfigurationWithTagUpdate
        TinyGoServiceScope.getScope(project).launch(ModalityState.current().asContextElement()) {
            val output =
                project
                    .service<TinyGoInfoExtractor>()
                    .extractTinyGoInfo(extractionSettings, CachedGoRootInvalidator(project))
                    ?: return@launch
            thisLogger().trace(output)
            extractionSettings.updateFromTinyGoInfo(output)
            withContext(Dispatchers.EDT) {
                if (tinyGoSettings === extractionSettings) {
                    propertiesWrapper.reset()
                }
            }
        }
    }

    override fun reset() {
        tinyGoSettings = TinyGoConfigurationWithTagUpdate(project, this::callExtractor)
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
