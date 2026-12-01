package org.jetbrains.tinygoplugin.ui

import com.intellij.json.JsonFileType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.observable.properties.GraphProperty
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.ui.ContextHelpLabel
import com.intellij.ui.TextFieldWithHistoryWithBrowseButton
import com.intellij.ui.components.textFieldWithHistoryWithBrowseButton
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.COLUMNS_LARGE
import com.intellij.ui.dsl.builder.COLUMNS_MEDIUM
import com.intellij.ui.dsl.builder.COLUMNS_SHORT
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.MutableProperty
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.launchOnShow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.tinygoplugin.TinyGoBundle
import org.jetbrains.tinygoplugin.configuration.ConfigurationWithHistory
import org.jetbrains.tinygoplugin.configuration.GarbageCollector
import org.jetbrains.tinygoplugin.configuration.Scheduler
import org.jetbrains.tinygoplugin.configuration.createTargetWrapper
import org.jetbrains.tinygoplugin.configuration.serialize
import org.jetbrains.tinygoplugin.sdk.TinyGoSdk
import org.jetbrains.tinygoplugin.sdk.TinyGoSdkChooserCombo
import org.jetbrains.tinygoplugin.sdk.nullSdk
import org.jetbrains.tinygoplugin.services.TinyGoConfigurationWithTagUpdate
import org.jetbrains.tinygoplugin.services.TinyGoServiceScope
import java.awt.event.ItemEvent
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JPanel

fun generateTinyGoNewProjectSettingsPanel(
    project: Project?,
    projectPathSupplier: () -> String,
    wrapper: TinyGoPropertiesWrapper,
    parent: Disposable,
): JPanel =
    panel {
        tinyGoSettings(project, projectPathSupplier, wrapper, parent, deferSdkDownload = true, selectFirstSdk = true)
    }

private fun AtomicBoolean.lockOrSkip(action: () -> Unit) {
    if (!compareAndSet(false, true)) return
    try {
        action()
    } finally {
        set(false)
    }
}

fun TinyGoSdkChooserCombo.bind(property: GraphProperty<TinyGoSdk>) {
    val mutex = AtomicBoolean()
    property.afterChange {
        mutex.lockOrSkip {
            if (it != nullSdk && it.homeUrl.isNotEmpty()) {
                addSdk(it, true)
                selectSdkByUrl(it.homeUrl)
            } else {
                selectSdkByUrl(nullSdk.homeUrl)
            }
        }
    }

    addChangedListener {
        mutex.lockOrSkip {
            val selected = this.sdk
            property.set(selected)
        }
    }
}

@Suppress("UnusedParameter")
fun Row.tinyGoSdkComboChooser(
    project: Project?,
    projectPathSupplier: () -> String,
    property: GraphProperty<TinyGoSdk>,
    parentDisposable: Disposable,
    deferSdkDownload: Boolean,
    selectFirstSdk: Boolean,
): Cell<TinyGoSdkChooserCombo> =
    cell(TinyGoSdkChooserCombo(projectPathSupplier, project, deferSdkDownload))
        .align(Align.FILL)
        .applyToComponent {
            this.launchOnShow("tinyGoSdkComboChooser", Dispatchers.Default) {
                val currentSdk: TinyGoSdk = property.get()
                if (currentSdk != nullSdk && currentSdk.homeUrl.isNotEmpty()) {
                    withContext(Dispatchers.EDT) {
                        addSdk(currentSdk, true)
                        selectSdkByUrl(currentSdk.homeUrl)
                    }
                } else if (selectFirstSdk) {
                    selectFirstNotNullSdk()
                    val firstSdk = comboBox.model.selectedItem as TinyGoSdk
                    withContext(Dispatchers.EDT) {
                        property.set(firstSdk)
                    }
                } else {
                    withContext(Dispatchers.EDT) {
                        selectSdkByUrl(nullSdk.homeUrl)
                    }
                }
            }
            Disposer.register(parentDisposable, this)
        }.bind(
            { component: TinyGoSdkChooserCombo -> component.sdk },
            { component: TinyGoSdkChooserCombo, value: TinyGoSdk ->
                if (value != nullSdk && value.homeUrl.isNotEmpty()) {
                    component.addSdk(value, true)
                    component.selectSdkByUrl(value.homeUrl)
                } else {
                    component.selectSdkByUrl(nullSdk.homeUrl)
                }
            },
            UIPropertyAdapter(property),
        ).applyToComponent { bind(property) }

private const val SDK_LABEL = "ui.sdk"
private const val TARGET_LABEL = "ui.target.platform"
private const val COMPILER_PARAMETERS_LABEL = "ui.compiler"
private const val HELP_AUTO = "ui.help.auto"
private const val GC_LABEL = "ui.gc"
private const val SCHEDULER_LABEL = "ui.scheduler"
private const val TARGET_BROWSE_DIALOG_TITLE = "ui.target.dialogTitle"

private fun Panel.tinyGoSettings(
    project: Project?,
    projectPathSupplier: () -> String,
    wrapper: TinyGoPropertiesWrapper,
    parentDisposable: Disposable,
    deferSdkDownload: Boolean = false,
    selectFirstSdk: Boolean = false,
) {
    lateinit var tinyGoSdkComboChooser: Cell<TinyGoSdkChooserCombo>
    row(TinyGoBundle.message(SDK_LABEL)) {
        tinyGoSdkComboChooser =
            tinyGoSdkComboChooser(
                project,
                projectPathSupplier,
                wrapper.tinyGoSdkPath,
                parentDisposable,
                deferSdkDownload,
                selectFirstSdk,
            )
    }
    panel {
        group(TinyGoBundle.message(COMPILER_PARAMETERS_LABEL)) {
            row(TinyGoBundle.message(TARGET_LABEL)) {
                targetChooser(project, wrapper, tinyGoSdkComboChooser)
            }
            row(TinyGoBundle.message(GC_LABEL)) {
                comboBox(GarbageCollector.entries.toSet())
                    .bindItem(wrapper.gc)
                    .columns(COLUMNS_SHORT)
                autoHelpLabel()
            }
            row(TinyGoBundle.message(SCHEDULER_LABEL)) {
                comboBox(Scheduler.entries.toSet())
                    .bindItem(wrapper.scheduler)
                    .columns(COLUMNS_SHORT)
                autoHelpLabel()
            }
            row {
                exportButton(project, wrapper)
            }
        }
    }
}

private fun Row.targetChooser(
    project: Project?,
    wrapper: TinyGoPropertiesWrapper,
    sdk: Cell<TinyGoSdkChooserCombo>,
) {
    val jsonChooser =
        FileChooserDescriptor(true, false, false, false, false, false)
            .withFileFilter { it.fileType == JsonFileType.INSTANCE }
            .withTitle(TinyGoBundle.message(TARGET_BROWSE_DIALOG_TITLE))
    cell(textFieldWithHistoryWithBrowseButton(project, jsonChooser, { wrapper.userTargets }))
        .align(Align.FILL)
        .bind(
            { component: TextFieldWithHistoryWithBrowseButton -> component.text },
            { component: TextFieldWithHistoryWithBrowseButton, value: String ->
                component.text = value
                val historyIndex = component.childComponent.history.indexOf(value)
                if (historyIndex >= 0) {
                    component.childComponent.selectedIndex = historyIndex
                }
            },
            UIPropertyAdapter(wrapper.target),
        ).applyToComponent {
            var updatingHistory = false

            fun currentHistoryConfig(): ConfigurationWithHistory? =
                wrapper.obj.tinyGoSettings as? ConfigurationWithHistory
                    ?: (wrapper.obj.tinyGoSettings as? TinyGoConfigurationWithTagUpdate)?.settings as? ConfigurationWithHistory

            fun refreshTargetsHistory() {
                val currentTarget = wrapper.target.get()
                val targets = wrapper.userTargets
                updatingHistory = true
                try {
                    childComponent.history = targets
                    if (currentTarget.isNotEmpty()) {
                        childComponent.text = currentTarget
                        val historyIndex = childComponent.history.indexOf(currentTarget)
                        if (historyIndex >= 0) {
                            childComponent.selectedIndex = historyIndex
                        }
                    } else if (wrapper.tinyGoSdkPath.get() != nullSdk && targets.isNotEmpty()) {
                        val firstTarget = targets.first()
                        childComponent.text = firstTarget
                        childComponent.selectedIndex = 0
                        wrapper.target.set(firstTarget)
                    }
                } finally {
                    updatingHistory = false
                }
            }

            fun bindTargetsCallback() {
                currentHistoryConfig()?.onTargetsLoaded = ::refreshTargetsHistory
            }

            bindTargetsCallback()
            Disposer.register(sdk.component) {
                currentHistoryConfig()?.onTargetsLoaded = null
            }
            val initial = wrapper.target.get()
            if (initial.isNotEmpty()) {
                text = initial
                val historyIndex = childComponent.history.indexOf(initial)
                if (historyIndex >= 0) {
                    childComponent.selectedIndex = historyIndex
                }
            }
            wrapper.target.afterChange {
                if (childComponent.text != it) {
                    childComponent.text = it
                    val historyIndex = childComponent.history.indexOf(it)
                    if (historyIndex >= 0) {
                        childComponent.selectedIndex = historyIndex
                    }
                }
            }
            childComponent.addItemListener {
                if (!updatingHistory && it.stateChange == ItemEvent.SELECTED) {
                    val newItem = (it.item as? String) ?: ""
                    if (newItem.isNotEmpty() && newItem != wrapper.target.get()) {
                        wrapper.target.set(newItem)
                    }
                }
            }
            wrapper.tinyGoSdkPath.afterChange {
                bindTargetsCallback()
                refreshTargetsHistory()
            }
            sdk.component.addChangedListener {
                bindTargetsCallback()
                refreshTargetsHistory()
            }
        }
}

private class UIPropertyAdapter<T>(
    private val property: GraphProperty<T>,
) : MutableProperty<T> {
    override fun get(): T = property.get()

    override fun set(value: T) {
        property.set(value)
    }
}

private const val EXPORT_TARGET_BUTTON = "ui.target.export"
private const val EXPORT_TARGET_DIALOG_TITLE = "ui.target.export.dialog.title"
private const val EXPORT_TARGET_DIALOG_DESCRIPTION = "ui.target.export.dialog.description"

fun Row.exportButton(
    project: Project?,
    wrapper: TinyGoPropertiesWrapper,
) {
    button(TinyGoBundle.message(EXPORT_TARGET_BUTTON)) {
        TinyGoServiceScope.getScope(project).launch(ModalityState.current().asContextElement()) {
            val target = createTargetWrapper(wrapper) ?: return@launch
            val jsonChooser =
                FileSaverDescriptor(
                    TinyGoBundle.message(EXPORT_TARGET_DIALOG_TITLE),
                    TinyGoBundle.message(EXPORT_TARGET_DIALOG_DESCRIPTION),
                    JsonFileType.DEFAULT_EXTENSION,
                )
            var file =
                withContext(Dispatchers.EDT) {
                    val chooserDialog =
                        service<FileChooserFactory>()
                            .createSaveFileDialog(jsonChooser, null)
                            .save(null)
                    chooserDialog?.file
                } ?: return@launch
            if (!file.name.endsWith(".json")) {
                file = File(file.path + ".json")
            }
            withContext(Dispatchers.IO) {
                file.writeText(target.serialize())
            }
        }
    }
}

fun Row.autoHelpLabel() {
    cell(ContextHelpLabel.create(TinyGoBundle.message(HELP_AUTO)))
}

fun generateSettingsPanel(
    project: Project,
    wrapper: TinyGoPropertiesWrapper,
    parentDisposable: Disposable,
) = panel {
    tinyGoSettings(project, { project.basePath.orEmpty() }, wrapper, parentDisposable)
    row("GOOS") {
        textField()
            .bindText(wrapper.goOs)
            .columns(COLUMNS_MEDIUM)
    }
    row("GOARCH") {
        textField()
            .bindText(wrapper.goArch)
            .columns(COLUMNS_MEDIUM)
    }
    row("Go tags") {
        expandableTextField()
            .bindText(wrapper.goTags)
            .columns(COLUMNS_LARGE)
    }
}
