package org.jetbrains.tinygoplugin.configuration

import com.goide.GoLibrariesUtil
import com.goide.project.GoModuleSettings
import com.goide.sdk.GoSdk
import com.goide.sdk.GoSdkService
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.RootsChangeRescanningInfo
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.util.application
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.messages.MessageBus
import org.jetbrains.tinygoplugin.sdk.nullSdk
import org.jetbrains.tinygoplugin.services.TinyGoLibraryLayoutService
import org.jetbrains.tinygoplugin.services.resetGoFlags
import org.jetbrains.tinygoplugin.services.scheduleExtractTinyGoSettings
import java.util.EventListener
import java.util.concurrent.atomic.AtomicReference

internal class GoSdkChangeListener(
    private val project: Project,
) : ModuleRootListener {
    private val lastGoSdkUrl = AtomicReference<String?>(currentGoSdkUrl())

    private fun currentGoSdkUrl(): String? =
        project
            .service<GoSdkService>()
            .getSdk(null)
            .homeUrl
            .ifEmpty { null }

    override fun rootsChanged(event: ModuleRootEvent) {
        val currentGoSdkUrl = currentGoSdkUrl() ?: return
        val previousGoSdkUrl = lastGoSdkUrl.getAndSet(currentGoSdkUrl)
        if (previousGoSdkUrl != null && previousGoSdkUrl != currentGoSdkUrl) {
            logger<GoSdkChangeListener>().debug(
                "Go SDK changed from '$previousGoSdkUrl' to '$currentGoSdkUrl'; updating cached GOROOT",
            )
            scheduleExtractTinyGoSettings(project)
        }
    }
}

internal class CachedGoRootUpdater : GoModuleSettings.BuildTargetListener {
    companion object {
        val logger = logger<CachedGoRootUpdater>()
    }

    override fun changed(
        module: Module,
        batchUpdate: Boolean,
    ) {
        val project = module.project
        if (!project.isDisposed) {
            application.invokeLater {
                if (!project.isDisposed) {
                    updateExtLibrariesAndCleanCache(project)
                }
            }
        }
    }
}

interface TinyGoExtractionFailureListener : EventListener {
    fun onExtractionFailure()
}

class CachedGoRootInvalidator(
    private val project: Project,
) : TinyGoExtractionFailureListener {
    override fun onExtractionFailure() {
        project.service<TinyGoLibraryLayoutService>().clear()
        val tinyGoSettings = project.tinyGoConfiguration()
        tinyGoSettings.sdk = nullSdk
        tinyGoSettings.goOS = ""
        tinyGoSettings.goArch = ""
        tinyGoSettings.goTags = ""
        tinyGoSettings.cachedGoRoot = GoSdk.NULL
        tinyGoSettings.saveState(project)
        resetGoFlags(project)
        sendReloadLibrariesSignal(project)
        updateExtLibrariesAndCleanCache(project)
    }
}

@RequiresEdt
internal fun updateExtLibrariesAndCleanCache(project: Project) {
    if (!project.isDisposed) {
        application.assertIsDispatchThread()
        GoLibrariesUtil.updateLibraries(project, RootsChangeRescanningInfo.TOTAL_RESCAN, { }, null)
    }
}

fun sendReloadLibrariesSignal(project: Project) {
    if (!project.isDisposed) {
        val messageBus: MessageBus = project.messageBus
        val modules = ModuleManager.getInstance(project).modules
        modules.forEach { messageBus.syncPublisher(GoModuleSettings.BUILD_TARGET_TOPIC).changed(it, true) }
    }
}
