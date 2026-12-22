package dev.knap43.reader.reader

/**
 * Holds an EPUB page still while text on it is selected. Safe to run more than once on a page.
 *
 * When a selection handle crosses the gap between two paragraphs, Chromium scrolls sideways to
 * bring that spot "into view", partway to the next or previous page. Readium keeps this scroll off
 * the screen, but the web view then looks the finger up on the shifted page, so the selection leapt
 * to text on another page and back for as long as the handle was dragged.
 */
internal const val SELECTION_LOCK_SCRIPT = """
(function() {
    if (window.__selectionLock) return;
    window.__selectionLock = true;
    var held = null;
    function hold() {
        var root = document.scrollingElement;
        if (!root || held === null) return;
        var moved = root.scrollLeft - held;
        if (Math.abs(moved) < 1) return;
        // A whole number of pages is a real page turn; anything else is the selection's doing.
        var pages = moved / window.innerWidth;
        if (Math.abs(pages - Math.round(pages)) < 0.01) held = root.scrollLeft;
        else root.scrollLeft = held;
    }
    function selectionChanged() {
        var selection = window.getSelection();
        if (!selection || selection.isCollapsed) {
            hold();
            held = null;
            return;
        }
        if (held === null) {
            var width = window.innerWidth;
            held = Math.round(document.scrollingElement.scrollLeft / width) * width;
        }
        hold();
    }
    document.addEventListener('selectionchange', selectionChanged);
    window.addEventListener('scroll', hold, true);
    selectionChanged();
})();
"""
