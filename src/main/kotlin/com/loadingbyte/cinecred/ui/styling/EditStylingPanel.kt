package com.loadingbyte.cinecred.ui.styling

import com.loadingbyte.cinecred.common.Severity
import com.loadingbyte.cinecred.common.l10n
import com.loadingbyte.cinecred.drawer.DrawnProject
import com.loadingbyte.cinecred.drawer.DrawnStageInfo
import com.loadingbyte.cinecred.imaging.Picture
import com.loadingbyte.cinecred.imaging.Tape
import com.loadingbyte.cinecred.project.*
import com.loadingbyte.cinecred.ui.ProjectController
import com.loadingbyte.cinecred.ui.Shortcut
import com.loadingbyte.cinecred.ui.Shortcut.*
import com.loadingbyte.cinecred.ui.comms.DockableId
import com.loadingbyte.cinecred.ui.helper.*
import kotlinx.collections.immutable.toPersistentList
import net.miginfocom.layout.PlatformDefaults
import net.miginfocom.layout.UnitValue
import net.miginfocom.swing.MigLayout
import java.awt.*
import java.awt.event.ActionEvent
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.awt.event.KeyEvent
import java.util.*
import javax.swing.*
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt


class EditStylingPanel(private val ctrl: ProjectController) :
    DockingFrame.Dockable(
        dockableId = DockableId.STYLING.name,
        title = l10n("ui.styling.title"),
        icon = DockableId.STYLING.icon
    ) {

    // ========== ENCAPSULATION LEAKS ==========
    @Deprecated("ENCAPSULATION LEAK") val leakedSplitPane: JSplitPane
    @Deprecated("ENCAPSULATION LEAK") val leakedAddPageStyleButton: JButton
    @Deprecated("ENCAPSULATION LEAK") val leakedAddContentStyleButton: JButton
    @Deprecated("ENCAPSULATION LEAK") val leakedRemoveStyleButton: JButton
    @Deprecated("ENCAPSULATION LEAK") val leakedStylingTree get() = stylingTree
    @Deprecated("ENCAPSULATION LEAK") val leakedGlobalForm get() = globalForm
    @Deprecated("ENCAPSULATION LEAK") val leakedPageStyleForm get() = pageStyleForm
    @Deprecated("ENCAPSULATION LEAK") val leakedContentStyleForm get() = contentStyleForm
    @Deprecated("ENCAPSULATION LEAK") val leakedLetterStyleForm get() = letterStyleForm
    @Deprecated("ENCAPSULATION LEAK") val leakedPictureStyleForm get() = pictureStyleForm
    @Deprecated("ENCAPSULATION LEAK") val leakedRebuildForResWidget get() = rebuildForResWidget
    @Deprecated("ENCAPSULATION LEAK") val leakedRebuildForFPSWidget get() = rebuildForFPSWidget
    // =========================================

    private val keyListeners = mutableListOf<KeyListener>()

    fun onKeyEvent(event: KeyEvent): Boolean =
        keyListeners.any { it.onKeyEvent(event) }

    private val rebuildForResWidget = ScaleActionWidget(doubleArrayOf(0.25, 0.5, 2.0, 4.0))
    private val rebuildForFPSWidget = ScaleActionWidget(doubleArrayOf(0.25, 0.5, 2.0, 4.0))

    private val globalForm = StyleForm(
        Global::class.java, extraFormRows = mapOf(
            1 to Form.FormRow(l10n("ui.styling.global.rebuildForResolution"), rebuildForResWidget),
            3 to Form.FormRow(l10n("ui.styling.global.rebuildForFPS"), rebuildForFPSWidget)
        )
    )
    private val pageStyleForm = StyleForm(PageStyle::class.java)
    private val contentStyleForm = StyleForm(ContentStyle::class.java)
    private val letterStyleForm = StyleForm(LetterStyle::class.java)
    private val transitionStyleForm = StyleForm(TransitionStyle::class.java)
    private val pictureStyleForm = StyleForm(PictureStyle::class.java, latent = setOf(PopupStyle::volatile.st()))
    private val tapeStyleForm = StyleForm(TapeStyle::class.java, latent = setOf(PopupStyle::volatile.st()))

    // Create a panel with the four style editing forms.
    private val rightPanelCards = CardLayout()
    private val rightPanel = JPanel(rightPanelCards).apply {
        val bw = UIManager.getInt("Component.borderWidth")
        border = BorderFactory.createMatteBorder(0, bw, 0, 0, UIManager.getColor("Component.borderColor"))
        add(JPanel(), "Blank")
        add(newStyleFormScrollPane(globalForm), "Global")
        add(newStyleFormScrollPane(pageStyleForm), "PageStyle")
        add(newStyleFormScrollPane(contentStyleForm), "ContentStyle")
        add(newStyleFormScrollPane(letterStyleForm), "LetterStyle")
        add(newStyleFormScrollPane(transitionStyleForm), "TransitionStyle")
        add(newStyleFormScrollPane(pictureStyleForm), "PictureStyle")
        add(newStyleFormScrollPane(tapeStyleForm), "TapeStyle")
    }

    private val stylingTree = StylingTree()

    // Wire up an adjuster that we can call when various events happen, upon which it will update the StyleForms.
    private val formAdjuster = StyleFormAdjuster(
        listOf(
            globalForm,
            pageStyleForm, contentStyleForm, letterStyleForm, transitionStyleForm, pictureStyleForm, tapeStyleForm
        ),
        getCurrentStyling = ::styling,
        getCurrentStyleInActiveForm = { stylingTree.selected as Style? }
    )

    // Cache the Styling which is currently stored in the tree, so that we don't have to repeatedly regenerate it.
    private var styling: Styling? = null

    // We increase this counter each time a new form is opened. It is used to tell apart multiple edits
    // of the same widget but in different styles.
    private var openCounter = 0

    private var blockStylingHistoryUpdates = 0

    init {
        stylingTree.onDeselect = ::openBlank
        stylingTree.addSingletonType(
            presetGlobal(), l10n("ui.styling.globalStyling"), GLOBE_ICON,
            onSelect = { openGlobal(it, globalForm, "Global") }
        )
        stylingTree.addListType(
            PageStyle::class.java, l10n("ui.styling.pageStyles"), PAGE_ICON,
            onSelect = { openListedStyle(it, pageStyleForm, "PageStyle") },
            objToIdentity = PageStyle::identity,
            objToString = PageStyle::name
        )
        stylingTree.addListType(
            ContentStyle::class.java, l10n("ui.styling.contentStyles"), LAYOUT_ICON,
            onSelect = { openListedStyle(it, contentStyleForm, "ContentStyle") },
            objToIdentity = ContentStyle::identity,
            objToString = ContentStyle::name
        )
        stylingTree.addListType(
            LetterStyle::class.java, l10n("ui.styling.letterStyles"), LETTERS_ICON,
            onSelect = { openListedStyle(it, letterStyleForm, "LetterStyle") },
            objToIdentity = LetterStyle::identity,
            objToString = LetterStyle::name
        )
        stylingTree.addListType(
            TransitionStyle::class.java, l10n("ui.styling.transitionStyles"), TRANSITION_ICON,
            onSelect = { openListedStyle(it, transitionStyleForm, "TransitionStyle") },
            objToIdentity = TransitionStyle::identity,
            objToString = TransitionStyle::name
        )
        stylingTree.addListType(
            PictureStyle::class.java, l10n("ui.styling.pictureStyles"), PICTURE_ICON,
            onSelect = { openListedStyle(it, pictureStyleForm, "PictureStyle") },
            objToIdentity = PictureStyle::identity,
            objToString = PictureStyle::name,
            isVolatile = PictureStyle::volatile
        )
        stylingTree.addListType(
            TapeStyle::class.java, l10n("ui.styling.tapeStyles"), FILMSTRIP_ICON,
            onSelect = { openListedStyle(it, tapeStyleForm, "TapeStyle") },
            objToIdentity = TapeStyle::identity,
            objToString = TapeStyle::name,
            isVolatile = TapeStyle::volatile
        )

        // Add buttons for adding and removing style nodes.
        val addPageStyleButton = newToolbarButtonWithKeyListener(
            PAGE_ICON, l10n("ui.styling.addPageStyleTooltip"), STYLING_ADD_PAGE_STYLE
        ) {
            addAndSelectStyle(presetPageStyle().copy(name = l10n("ui.styling.newPageStyleName")))
        }
        val addContentStyleButton = newToolbarButtonWithKeyListener(
            LAYOUT_ICON, l10n("ui.styling.addContentStyleTooltip"), STYLING_ADD_CONTENT_STYLE
        ) {
            addAndSelectStyle(presetContentStyle().copy(name = l10n("ui.styling.newContentStyleName")))
        }
        val addLetterStyleButton = newToolbarButtonWithKeyListener(
            LETTERS_ICON, l10n("ui.styling.addLetterStyleTooltip"), STYLING_ADD_LETTER_STYLE
        ) {
            addAndSelectStyle(presetLetterStyle().copy(name = l10n("ui.styling.newLetterStyleName")))
        }
        val addTransitionStyleButton = newToolbarButtonWithKeyListener(
            TRANSITION_ICON, l10n("ui.styling.addTransitionStyleTooltip"), STYLING_ADD_TRANSITION_STYLE
        ) {
            addAndSelectStyle(presetTransitionStyle().copy(name = l10n("ui.styling.newTransitionStyleName")))
        }
        val addPictureStyleButton = newToolbarButtonWithKeyListener(
            PICTURE_ICON, l10n("ui.styling.addPictureStyleTooltip"), STYLING_ADD_PICTURE_STYLE
        ) {
            addAndSelectStyle(presetPictureStyle().copy(name = l10n("ui.styling.newPictureStyleName")))
        }
        val addTapeStyleButton = newToolbarButtonWithKeyListener(
            FILMSTRIP_ICON, l10n("ui.styling.addTapeStyleTooltip"), STYLING_ADD_TAPE_STYLE
        ) {
            addAndSelectStyle(presetTapeStyle().copy(name = l10n("ui.styling.newTapeStyleName")))
        }
        val duplicateStyleButton = newToolbarButton(
            DUPLICATE_ICON, l10n("ui.styling.duplicateStyleTooltip"), STYLING_DUPLICATE_STYLE, ::duplicateStyle
        )
        val removeStyleButton = newToolbarButton(
            TRASH_ICON, l10n("ui.styling.removeStyleTooltip"), STYLING_REMOVE_STYLE, ::removeStyle
        )

        // Add contextual keyboard shortcuts for the style duplication and removal buttons.
        stylingTree.getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).apply {
            put(STYLING_DUPLICATE_STYLE.run { KeyStroke.getKeyStroke(keyCode, modifiers) }, "duplicate")
            put(STYLING_REMOVE_STYLE.run { KeyStroke.getKeyStroke(keyCode, modifiers) }, "remove")
        }
        stylingTree.actionMap.put("duplicate", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) {
                duplicateStyle()
            }
        })
        stylingTree.actionMap.put("remove", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) {
                removeStyle()
            }
        })

        // Layout the buttons.
        val buttonPanel = JPanel(WrappingToolbarLayout(gap = 6)).apply {
            border = BorderFactory.createEmptyBorder(
                panelInsets(0), panelInsets(1), panelInsets(2),
                panelInsets(3) - UIManager.getInt("SplitPane.dividerSize")
            )
            add(addPageStyleButton)
            add(addContentStyleButton)
            add(addLetterStyleButton)
            add(addTransitionStyleButton)
            add(addPictureStyleButton)
            add(addTapeStyleButton)
            add(duplicateStyleButton)
            add(removeStyleButton)
        }

        val stylingTreeScrollPane = JScrollPane(stylingTree).apply {
            val bw = UIManager.getInt("Component.borderWidth")
            border = BorderFactory.createMatteBorder(bw, 0, 0, bw, UIManager.getColor("Component.borderColor"))
        }

        // Layout the tree and the button panel.
        val leftPanel = JPanel(BorderLayout()).apply {
            add(buttonPanel, BorderLayout.NORTH)
            add(stylingTreeScrollPane, BorderLayout.CENTER)
            minimumSize = Dimension(100, 0)
        }

        // Put everything together in a split pane.
        val splitPane = object : JSplitPane(HORIZONTAL_SPLIT, true, leftPanel, rightPanel) {
            var forceInitialDivLoc = true
            override fun doLayout() {
                // Until the split pane has settled, enforce the initial divider location right before each layout.
                if (forceInitialDivLoc && width > dividerSize)
                    setDividerLocation(0.225)
                super.doLayout()
            }
        }
        // Set forceInitialDivLoc to false after a couple of event cycles.
        addHierarchyListener(object : HierarchyListener {
            override fun hierarchyChanged(e: HierarchyEvent) {
                if (e.id == HierarchyEvent.HIERARCHY_CHANGED &&
                    e.changeFlags.toInt() and HierarchyEvent.SHOWING_CHANGED != 0
                ) {
                    removeHierarchyListener(this)
                    SwingUtilities.invokeLater { SwingUtilities.invokeLater { splitPane.forceInitialDivLoc = false } }
                }
            }
        })

        layout = MigLayout("insets 0")
        add(splitPane, "grow, push")

        @Suppress("DEPRECATION")
        leakedSplitPane = splitPane
        @Suppress("DEPRECATION")
        leakedAddPageStyleButton = addPageStyleButton
        @Suppress("DEPRECATION")
        leakedAddContentStyleButton = addContentStyleButton
        @Suppress("DEPRECATION")
        leakedRemoveStyleButton = removeStyleButton
    }

    private fun newStyleFormScrollPane(styleForm: StyleForm<*>) =
        JScrollPane(styleForm).apply { border = null }

    private fun newToolbarButtonWithKeyListener(
        icon: Icon,
        tooltip: String,
        shortcut: Shortcut,
        listener: () -> Unit
    ): JButton {
        keyListeners.add(KeyListener(shortcut, listener))
        return newToolbarButton(icon, tooltip, shortcut, listener)
    }

    private fun panelInsets(side: Int): Int {
        val v = PlatformDefaults.getPanelInsets(side)
        require((v.unit == UnitValue.LPX || v.unit == UnitValue.LPY) && v.operation == UnitValue.STATIC)
        return v.value.roundToInt()
    }

    private fun addAndSelectStyle(style: Style) {
        // Add the style.
        stylingTree.addListElement(style)
        // Rebuild the styling object and subsequently update the UI.
        styling = buildStyling()
        formAdjuster.onLoadStyling()
        // Select the new style in the tree. This will cause it to be opened.
        stylingTree.selected = style
        // Add an undo state.
        ctrl.stylingHistory.editedAndRedraw(styling!!, Pair(null, openCounter))
    }

    private fun duplicateStyle() {
        val style = stylingTree.selected
        if (style !is ListedStyle)
            return
        val newName = "${style.name} (${l10n("ui.styling.copiedStyleNameSuffix")})"
        var copiedStyle = style.copy(listOf(ListedStyle::name.st().notarize(newName)), identity = UUID.randomUUID())
        val updates = ensureConsistency(stylingTree.getList(style.javaClass) + copiedStyle)
        for ((oldStyle, newStyle) in updates)
            if (oldStyle === copiedStyle) copiedStyle = newStyle else stylingTree.updateListElement(oldStyle, newStyle)
        addAndSelectStyle(copiedStyle)
    }

    private fun removeStyle() {
        val style = stylingTree.selected
        if (style !is ListedStyle || style is PopupStyle && style.volatile)
            return
        val selRow = stylingTree.selectedRow
        // Remove the style.
        stylingTree.removeListElement(style)
        // Update other styles to retain consistency.
        val updates = ensureConsistencyAfterRemoval(stylingTree.getList(style.javaClass), style)
        updates.forEach(stylingTree::updateListElement)
        // Rebuild the styling object and subsequently update the UI.
        styling = buildStyling()
        formAdjuster.onLoadStyling()
        // Select the neighboring row in the tree. This will cause another style to be opened.
        stylingTree.selectedRow = selRow.coerceAtMost(stylingTree.rowCount - 1)
        // Add an undo state.
        ctrl.stylingHistory.editedAndRedraw(styling!!, Pair(null, openCounter))
    }

    private fun onChange(widget: Form.Widget<*>) {
        blockStylingHistoryUpdates++
        try {
            // Update the UI.
            formAdjuster.onChangeInActiveForm()
        } finally {
            blockStylingHistoryUpdates--
        }
        if (blockStylingHistoryUpdates == 0) {
            // Add an undo state.
            ctrl.stylingHistory.editedAndRedraw(styling!!, Pair(widget, openCounter))
        }
    }

    private fun openBlank() {
        formAdjuster.activeForm = null
        rightPanelCards.show(rightPanel, "Blank")
    }

    private fun openGlobal(style: Global, form: StyleForm<Global>, cardName: String) {
        // Strictly speaking, we wouldn't need to recreate the change listener each time the form is opened, but we do
        // it here nevertheless for symmetry with the openListedStyle() method.
        form.changeListeners.clear()
        form.changeListeners.add { widget ->
            stylingTree.setSingleton(form.save())
            val styling = buildStyling()
            this.styling = styling
            when (widget) {
                rebuildForResWidget -> {
                    // Make sure the width and height cannot fall below 1.
                    val scaling = rebuildForResWidget.value
                        .coerceAtLeast(1.0 / styling.global.resolution.run { min(widthPx, heightPx) })
                    setStyling(styling.scaleResolution(scaling))
                }
                rebuildForFPSWidget -> {
                    // Make sure the FPS numerator cannot fall below 1.
                    val scaling = rebuildForFPSWidget.value
                        .coerceAtLeast(1.0 / styling.global.fps.numerator)
                    setStyling(styling.scaleFPS(scaling))
                }
            }
            onChange(widget)
        }
        openStyle(style, form, cardName)
    }

    private fun <S : ListedStyle> openListedStyle(style: S, form: StyleForm<S>, cardName: String) {
        val consistencyRetainer = StylingConsistencyRetainer(styling!!, style)
        form.changeListeners.clear()
        form.changeListeners.add { widget ->
            var newStyle = form.save()
            // If the style has never been edited before, set its "volatile" flag to false.
            if (newStyle is PopupStyle && newStyle.volatile) {
                form.castToStyle(PopupStyle::class.java).openSingleSetting(PopupStyle::volatile.st(), false)
                newStyle = form.save()
            }
            stylingTree.updateListElement(style.javaClass.cast(stylingTree.selected), newStyle)
            styling = buildStyling()
            val updates = consistencyRetainer.ensureConsistencyAfterEdit(styling!!, newStyle)
            if (updates.isNotEmpty()) {
                updates.forEach(stylingTree::updateListElement)
                updates[newStyle]?.let { updatedNewStyle -> form.open(newStyle.javaClass.cast(updatedNewStyle)) }
                styling = buildStyling()
            }
            onChange(widget)
        }
        openStyle(style, form, cardName)
    }

    private fun <S : Style> openStyle(style: S, form: StyleForm<S>, cardName: String) {
        form.open(style)
        openCounter++
        formAdjuster.activeForm = form
        formAdjuster.onLoadStyleIntoActiveForm()
        rightPanelCards.show(rightPanel, cardName)
    }

    private fun buildStyling() = Styling(
        stylingTree.getSingleton(Global::class.java),
        stylingTree.getList(PageStyle::class.java).toPersistentList(),
        stylingTree.getList(ContentStyle::class.java).toPersistentList(),
        stylingTree.getList(LetterStyle::class.java).toPersistentList(),
        stylingTree.getList(TransitionStyle::class.java).toPersistentList(),
        stylingTree.getList(PictureStyle::class.java).toPersistentList(),
        stylingTree.getList(TapeStyle::class.java).toPersistentList()
    )

    fun setStyling(styling: Styling) {
        this.styling = styling

        stylingTree.setSingleton(styling.global)
        stylingTree.replaceAllListElementsKeepingAppearance(ListedStyle.CLASSES.flatMap { styling.getListedStyles(it) })
        formAdjuster.onLoadStyling()

        // Simulate the user selecting the node which is already selected currently. This will cause the selected style
        // to be reopened.
        stylingTree.triggerOnSelectOrOnDeselect()
    }

    fun updateProjectFontFamilies(projectFamilies: FontFamilies) {
        formAdjuster.updateProjectFontFamilies(projectFamilies)
    }

    fun updatePictureLoaders(pictureLoaders: Map<String, Picture.Loader>) {
        formAdjuster.updatePictureLoaders(pictureLoaders)
    }

    fun updateTapes(tapes: Map<String, Tape>) {
        formAdjuster.updateTapes(tapes)
    }

    fun updateProject(constraintViolations: List<ConstraintViolation>, drawnProject: DrawnProject?) {
        // Find the used styles.
        val usedStyles = drawnProject?.let { findUsedStyles(drawnProject.project) }

        // Find the icon severity per style.
        val severityPerStyle = HashMap<UUID, Severity>()
        for (violation in constraintViolations)
            severityPerStyle[violation.rootStyle.identity] = maxOf(
                violation.severity,
                severityPerStyle.getOrDefault(violation.rootStyle.identity, Severity.entries[0])
            )

        // Update the grayed-out statuses and the violation icons of styles.
        stylingTree.adjustAppearance(
            isGrayedOut = if (usedStyles == null) null else { style ->
                style is ListedStyle && usedStyles.none { it.identity == style.identity }
            },
            getExtraIcons = { style ->
                val severity = severityPerStyle[(style as Style).identity]
                if (severity == null || severity == Severity.INFO) emptyList() else listOf(severity.icon)
            }
        )

        // Assemble the override context. If the project couldn't be drawn, submit null, which will retain the old one.
        val submittedOverrideCtx = drawnProject?.let {
            // Find the runtime of the first credits sequence.
            val runtime =
                drawnProject.drawnCreditsBooks.firstOrNull()?.drawnCredits?.firstOrNull()?.video?.numFrames ?: 0

            // Find the runtime of the first occurrences of each individual scroll style.
            val scrollStyleRuntimes = HashMap<String, Int>()
            for (drawnCreditsBook in drawnProject.drawnCreditsBooks)
                for (drawnCredits in drawnCreditsBook.drawnCredits)
                    for (drawnPage in drawnCredits.drawnPages)
                        for ((stage, stageInfo) in drawnPage.page.stages.zip(drawnPage.stageInfo))
                            if (stageInfo is DrawnStageInfo.Scroll)
                                scrollStyleRuntimes.putIfAbsent(stage.style.name, stageInfo.frames)

            OverrideWidgetSpec.Context(runtime, scrollStyleRuntimes)
        }

        // Submit the constraint violations and override context.
        formAdjuster.updateConstraintViolationsAndOverrideCtx(constraintViolations, submittedOverrideCtx)
    }

    override fun getMinimumSize(): Dimension =
        if (isMinimumSizeSet) super.getMinimumSize() else Dimension(400, 150)


    /**
     * A wrapping LayoutManager similar to FlowLayout. In contrast to FlowLayout, this implementation increases the
     * minimum and preferred height of the container when wrapping occurs.
     */
    private class WrappingToolbarLayout(private val gap: Int) : LayoutManager {

        override fun addLayoutComponent(name: String, comp: Component) {}
        override fun removeLayoutComponent(comp: Component) {}
        override fun minimumLayoutSize(parent: Container) = preferredLayoutSize(parent)

        override fun preferredLayoutSize(parent: Container): Dimension {
            val rows = flowIntoRows(parent)
            val height = rows.sumOf(Row::height) + gap * (rows.size - 1)
            return Dimension(parent.width, height + parent.insets.run { top + bottom })
        }

        override fun layoutContainer(parent: Container) {
            val insets = parent.insets
            var y = insets.top
            for (row in flowIntoRows(parent)) {
                var x = insets.left + (parent.width - insets.run { left + right } - row.width) / 2
                for (comp in row.comps) {
                    val pref = comp.preferredSize
                    comp.setBounds(x, y, pref.width, pref.height)
                    x += pref.width + gap
                }
                y += row.height + gap
            }
        }

        private fun flowIntoRows(parent: Container): List<Row> {
            val rows = mutableListOf<Row>()

            var rowComps = mutableListOf<Component>()
            var rowWidth = 0
            var rowHeight = 0
            val availWidth = parent.width - parent.insets.run { left + right }
            for (idx in 0..<parent.componentCount) {
                val comp = parent.getComponent(idx)
                val pref = comp.preferredSize
                if (rowWidth == 0 || rowWidth + gap + pref.width <= availWidth) {
                    rowComps.add(comp)
                    if (rowWidth != 0) rowWidth += gap
                    rowWidth += pref.width
                    rowHeight = max(rowHeight, pref.height)
                } else {
                    rows.add(Row(rowComps, rowWidth, rowHeight))
                    rowComps = mutableListOf(comp)
                    rowWidth = pref.width
                    rowHeight = pref.height
                }
            }
            if (rowComps.isNotEmpty())
                rows.add(Row(rowComps, rowWidth, rowHeight))

            return rows
        }

        private class Row(val comps: List<Component>, val width: Int, val height: Int)

    }

}
