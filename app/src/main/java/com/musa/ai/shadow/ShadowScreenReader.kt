package com.musa.ai.shadow

import com.musa.ai.control.MusaAccessibilityService

/**
 * Source of the current screen as TEXT. The production implementation
 * reads the accessibility tree; tests use fakes. No implementation
 * takes or returns a screenshot.
 */
interface ShadowScreenSource {
    /** Null when the accessibility service is off or no window is readable. */
    fun readSnapshot(): ShadowScreenSnapshot?
}

/**
 * Reads visible elements from the existing [MusaAccessibilityService].
 * Password fields contribute only a placeholder label — their text is
 * never read. Every node obtained here is recycled here.
 */
class AccessibilityShadowScreenSource(
    private val serviceProvider: () -> MusaAccessibilityService? = {
        MusaAccessibilityService.instance
    },
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) : ShadowScreenSource {

    override fun readSnapshot(): ShadowScreenSnapshot? {
        val service = serviceProvider() ?: return null
        val root = service.rootNode() ?: return null
        val nodes = service.collectAllNodes(root)
        return try {
            val foreground = root.packageName?.toString()
                ?: service.currentPackage()
                ?: ""
            val raw = nodes
                .filter { it.isVisibleToUser }
                .map { node ->
                    ShadowScreenElement(
                        label = if (node.isPassword) {
                            ShadowSnapshotSanitizer.PASSWORD_PLACEHOLDER_AR
                        } else {
                            node.text?.toString()
                                ?: node.contentDescription?.toString()
                                ?: ""
                        },
                        viewId = node.viewIdResourceName,
                        className = node.className?.toString(),
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        password = node.isPassword,
                        scrollable = node.isScrollable
                    )
                }
            ShadowSnapshotSanitizer.sanitize(foreground, raw, clockMs())
        } finally {
            nodes.forEach { node ->
                try {
                    node.recycle()
                } catch (e: Exception) {
                    // Best-effort recycle, same as the existing adapter.
                }
            }
        }
    }
}
