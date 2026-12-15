package com.musa.ai.accessibility

import android.view.accessibility.AccessibilityNodeInfo
import com.musa.ai.control.MusaAccessibilityService

/**
 * Batch7 adaptation: Gemini's service patch assumed a new
 * `MusaAccessibilityService.activeDriver` companion in package
 * `com.musa.ai.accessibility`. The real service already exists as
 * `com.musa.ai.control.MusaAccessibilityService` (manifest-declared)
 * with a live `instance` companion, so instead of overwriting that
 * large service file this adapter implements [AccessibilityDriver]
 * over the existing instance. Every call still reaches the device
 * only through [GuardedAccessibilityExecutor] approval gating.
 *
 * Honest limits: system-setting writes and shell execution have no
 * wired backend in the service, so they fail closed instead of
 * pretending to succeed.
 */
class MusaAccessibilityDriverAdapter(
    private val serviceProvider: () -> MusaAccessibilityService? = {
        MusaAccessibilityService.instance
    }
) : AccessibilityDriver {

    override fun isConnected(): Boolean = serviceProvider() != null

    override fun currentForegroundPackage(): String =
        serviceProvider()?.currentPackage().orEmpty()

    override suspend fun readScreenHierarchy(includeInvisible: Boolean): String {
        val service = serviceProvider()
            ?: throw IllegalStateException("خدمة الوصول غير مفعّلة حاليًا.")
        val root = service.rootNode()
            ?: return "EMPTY_SCREEN"
        val nodes = service.collectAllNodes(root)
        return try {
            nodes
                .filter { includeInvisible || it.isVisibleToUser }
                .joinToString("\n") { node ->
                    val label = node.text?.toString()
                        ?: node.contentDescription?.toString()
                        ?: node.viewIdResourceName
                        ?: node.className?.toString()
                        ?: "node"
                    label.take(120)
                }
                .ifBlank { "EMPTY_SCREEN" }
        } finally {
            nodes.forEach { node ->
                try {
                    node.recycle()
                } catch (e: Exception) {
                    // Best-effort recycle.
                }
            }
        }
    }

    override suspend fun inspectNode(nodeIdOrText: String): String {
        val service = serviceProvider()
            ?: throw IllegalStateException("خدمة الوصول غير مفعّلة حاليًا.")
        val node = service.findByText(nodeIdOrText)
            ?: service.findByViewId(nodeIdOrText)
            ?: return "NODE_NOT_FOUND"
        return try {
            "text=${node.text} desc=${node.contentDescription} " +
                "id=${node.viewIdResourceName} clickable=${node.isClickable} " +
                "editable=${node.isEditable} visible=${node.isVisibleToUser}"
        } finally {
            try {
                node.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
        }
    }

    override suspend fun tapNodeOrPoint(labelOrId: String, x: Int?, y: Int?): Boolean {
        val service = serviceProvider() ?: return false
        if (x != null && y != null) return service.tapAt(x.toFloat(), y.toFloat())
        return service.clickByText(labelOrId) || service.clickByViewId(labelOrId)
    }

    override suspend fun longClickNode(labelOrId: String): Boolean {
        val service = serviceProvider() ?: return false
        val node = service.findByText(labelOrId)
            ?: service.findByViewId(labelOrId)
            ?: return false
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
        } catch (e: Exception) {
            false
        } finally {
            try {
                node.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
        }
    }

    override suspend fun typeTextIntoField(targetFieldLabel: String, text: String): Boolean {
        val service = serviceProvider() ?: return false
        val field = service.findByText(targetFieldLabel)
        if (field != null) {
            return try {
                service.typeInto(field, text)
            } finally {
                try {
                    field.recycle()
                } catch (e: Exception) {
                    // Best-effort recycle.
                }
            }
        }
        return service.typeIntoFirstEditable(text)
    }

    override suspend fun swipe(
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
        durationMs: Long
    ): Boolean {
        val service = serviceProvider() ?: return false
        // The existing service caps swipe duration itself (emergency
        // stop stays near-immediate), so durationMs is advisory here.
        return service.swipe(
            startX.toFloat(), startY.toFloat(), endX.toFloat(), endY.toFloat()
        )
    }

    override suspend fun performGlobal(actionName: String): Boolean {
        val service = serviceProvider() ?: return false
        return when (actionName.lowercase()) {
            "back" -> service.goBack()
            "home" -> service.goHome()
            "recents" -> service.goRecents()
            else -> false
        }
    }

    override suspend fun launchPackage(packageName: String): Boolean =
        serviceProvider()?.openApp(packageName) ?: false

    override suspend fun modifySetting(key: String, value: String): Boolean {
        // No wired settings backend in the service yet: fail closed.
        return false
    }

    override suspend fun executeShell(command: String): String {
        // No wired shell backend behind the driver yet: fail closed
        // with an explicit error instead of a fabricated success.
        throw IllegalStateException("تنفيذ أوامر Shell غير مربوط بخلفية تنفيذ بعد.")
    }
}
