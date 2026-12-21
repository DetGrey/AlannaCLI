package alanna.compose.parser.handlers

/**
 * Registry holding all active [ComposableCallHandler] strategies mapped by callee name.
 * Provides O(1) lookup during AST call expression dispatching in [alanna.compose.parser.ComposeIrTransformer].
 */
class ComposableHandlerRegistry(
    handlers: List<ComposableCallHandler> = defaultHandlers()
) {
    private val handlerMap: Map<String, ComposableCallHandler> = buildMap {
        for (handler in handlers) {
            for (callee in handler.supportedCallees) {
                put(callee, handler)
            }
        }
    }

    /**
     * Looks up the registered handler for the given [calleeName], or null if unsupported.
     */
    operator fun get(calleeName: String): ComposableCallHandler? = handlerMap[calleeName]

    companion object {
        /**
         * Creates the default suite of composable call handlers covering standard and flow containers,
         * lazy lists, visual leaf elements, text, styled containers, buttons, text fields,
         * scaffolds, app bars, dialogs, bottom sheets, dropdown menus, chips, badges, list items, menu items, tabs, and snackbars.
         */
        fun defaultHandlers(): List<ComposableCallHandler> = listOf(
            StandardContainerHandler(),
            LazyListHandler(),
            VisualLeafHandler(),
            TextHandler(),
            StyledContainerHandler(),
            ButtonHandler(),
            TextFieldHandler(),
            ScaffoldHandler(),
            AppBarHandler(),
            DialogHandler(),
            ModalBottomSheetHandler(),
            DropdownMenuHandler(),
            ChipHandler(),
            BadgeHandler(),
            ListRowHandler(),
            TabHandler(),
            SnackbarHandler(),
            SearchBarHandler(),
            SegmentedButtonHandler(),
            NavigationHandler(),
            TooltipHandler()
        )
    }
}
