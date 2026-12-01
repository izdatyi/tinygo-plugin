package org.jetbrains.tinygoplugin.services

import com.goide.project.GoModuleSettings
import com.goide.sdk.GoSdk
import com.intellij.execution.RunManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.util.application
import com.intellij.util.xmlb.XmlSerializerUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.tinygoplugin.configuration.GarbageCollector
import org.jetbrains.tinygoplugin.configuration.Scheduler
import org.jetbrains.tinygoplugin.configuration.TinyGoConfiguration
import org.jetbrains.tinygoplugin.configuration.TinyGoSdkList
import org.jetbrains.tinygoplugin.configuration.sendReloadLibrariesSignal
import org.jetbrains.tinygoplugin.configuration.tinyGoConfiguration
import org.jetbrains.tinygoplugin.configuration.updateExtLibrariesAndCleanCache
import org.jetbrains.tinygoplugin.runconfig.TinyGoRunConfiguration
import org.jetbrains.tinygoplugin.sdk.TinyGoDownloadSdkService
import org.jetbrains.tinygoplugin.sdk.TinyGoDownloadingSdk
import org.jetbrains.tinygoplugin.sdk.computeVersion
import org.jetbrains.tinygoplugin.sdk.nullSdk

fun scheduleExtractTinyGoSettings(project: Project) {
    val extractor = project.service<TinyGoInfoExtractor>()
    if (!extractor.extractPending.compareAndSet(false, true)) return
    application.invokeLater(
        {
            if (project.isDisposed) {
                extractor.extractPending.set(false)
                return@invokeLater
            }
            val settings = project.tinyGoConfiguration()
            if (!settings.enabled) {
                extractor.extractPending.set(false)
                return@invokeLater
            }
            extractTinyGoSettings(project, settings)
        },
        ModalityState.any(),
    )
}

fun extractTinyGoSettings(
    project: Project,
    tinyGoSettings: TinyGoConfiguration,
) {
    val modality = if (application.isDispatchThread) ModalityState.current() else ModalityState.nonModal()
    TinyGoServiceScope.getScope(project).launch(modality.asContextElement()) {
        val extractor = project.service<TinyGoInfoExtractor>()
        try {
            extractor.extractMutex.withLock {
                if (project.isDisposed) return@withLock
                val downloadingSdk = tinyGoSettings.sdk as? TinyGoDownloadingSdk
                if (downloadingSdk != null) {
                    val downloadService = service<TinyGoDownloadSdkService>()
                    downloadService.downloadTinyGoSdk(downloadingSdk, project) { }
                    tinyGoSettings.sdk = downloadService.awaitDownloadedSdk(downloadingSdk)
                } else if (!project.tinyGoConfiguration().enabled) {
                    return@withLock
                }
                val currentSdk = tinyGoSettings.sdk
                if (withContext(Dispatchers.IO) { currentSdk.computeVersion(project) }) {
                    tinyGoSettings.sdk = currentSdk
                    service<TinyGoSdkList>().addSdk(currentSdk)
                }
                if (tinyGoSettings.targetPlatform.isEmpty()) {
                    extractor.extractTinyGoInfo(tinyGoSettings)
                    return@withLock
                }
                val output = extractor.extractTinyGoInfo(tinyGoSettings)
                if (output != null) {
                    tinyGoSettings.extractTinyGoInfo(output)
                }
                val extractedValid =
                    output != null &&
                        tinyGoSettings.cachedGoRoot != GoSdk.NULL &&
                        readAction { tinyGoSettings.cachedGoRoot.srcDir != null }
                withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
                    if (!project.isDisposed) {
                        if (extractedValid) {
                            tinyGoSettings.saveState(project)
                            propagateGoFlags(project, tinyGoSettings)
                        } else {
                            project.service<TinyGoLibraryLayoutService>().clear()
                            val resetConfig = project.tinyGoConfiguration()
                            resetConfig.sdk = nullSdk
                            resetConfig.goOS = ""
                            resetConfig.goArch = ""
                            resetConfig.goTags = ""
                            resetConfig.cachedGoRoot = GoSdk.NULL
                            resetConfig.saveState(project)
                            resetGoFlags(project)
                        }
                        sendReloadLibrariesSignal(project)
                        updateExtLibrariesAndCleanCache(project)
                        extractor.onSettingsUpdatedEdt?.invoke()
                    }
                }
            }
        } finally {
            extractor.extractPending.set(false)
        }
    }
}

fun propagateGoFlags(
    project: Project,
    settings: TinyGoConfiguration,
) {
    val modules = ModuleManager.getInstance(project).modules
    if (modules.isEmpty()) {
        logger<TinyGoSettingsService>().warn("Could not find go modules")
        return
    }
    for (module in modules) {
        val goSettings = GoModuleSettings.getInstance(module)
        val buildSettings = com.goide.project.GoBuildTargetSettings()
        XmlSerializerUtil.copyBean(goSettings.buildTargetSettings, buildSettings)
        buildSettings.arch = settings.goArch
        buildSettings.os = settings.goOS
        buildSettings.customFlags =
            settings.goTags
                .split(' ')
                .filter { it.isNotBlank() }
                .toTypedArray()
        goSettings.buildTargetSettings = buildSettings
    }
    project.save()
}

fun resetGoFlags(project: Project) {
    val modules = ModuleManager.getInstance(project).modules
    if (modules.isEmpty()) {
        logger<TinyGoSettingsService>().warn("Could not find go modules")
        return
    }
    for (module in modules) {
        val goSettings = GoModuleSettings.getInstance(module)
        val buildSettings = com.goide.project.GoBuildTargetSettings()
        goSettings.buildTargetSettings = buildSettings
    }
    project.save()
}

fun updateTinyGoRunConfigurations(
    project: Project,
    settings: TinyGoConfiguration,
) {
    val configurations =
        RunManager
            .getInstance(project)
            .allConfigurationsList
            .filterIsInstance<TinyGoRunConfiguration>()
    configurations.forEach {
        it.runConfig.targetPlatform = settings.targetPlatform
        it.runConfig.scheduler = settings.scheduler
        it.runConfig.gc = settings.gc
    }
}

fun tinyGoArguments(settings: TinyGoConfiguration): List<String> {
    val parameters = mutableListOf("-target", settings.targetPlatform)
    if (settings.scheduler != Scheduler.AUTO_DETECT) {
        parameters.addAll(listOf("-scheduler", settings.scheduler.cmd))
    }
    if (settings.gc != GarbageCollector.AUTO_DETECT) {
        parameters.addAll(listOf("-gc", settings.gc.cmd))
    }
    return parameters
}
