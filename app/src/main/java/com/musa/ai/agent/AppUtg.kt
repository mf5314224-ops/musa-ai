package com.musa.ai.agent

import java.util.ArrayDeque

/**
 * Static UI Transition Graph (UTG) of the Musa AI app.
 *
 * Follows Agent+P (Ma, Xiao & Ye, arXiv:2510.06042): model the app as a
 * graph (nodes = screens, edges = user-triggered transitions) and solve
 * the route symbolically — +14.31% success and −37.70% action steps on
 * AndroidWorld — instead of letting the LLM hallucinate a route that
 * does not exist in the app. A full ICCBot/FlowDroid UTG is a research
 * build; this static graph derived from the Compose navigation graph in
 * MainActivity is the cheap, deterministic analogue.
 *
 * Nodes are the three screens of the app. Edges come from MainActivity:
 *  - Chat → Settings (open settings button)
 *  - Settings → Chat (back button, when a model is downloaded or cloud is on)
 *  - Settings → Download (back button, when no model is downloaded and cloud is off)
 *  - Download → Settings (open settings button)
 *  - Download → Chat (once a model is downloaded or cloud is enabled)
 */
enum class AppScreen(val route: String) {
    CHAT("chat"),
    DOWNLOAD("download"),
    SETTINGS("settings");

    companion object {
        fun fromRoute(route: String): AppScreen =
            AppScreen.entries.firstOrNull { it.route == route } ?: CHAT
    }
}

object AppUtg {

    /** Directed edges: from-screen → screens reachable in one tap. */
    private val edges: Map<AppScreen, List<AppScreen>> = mapOf(
        AppScreen.CHAT to listOf(AppScreen.SETTINGS),
        AppScreen.SETTINGS to listOf(AppScreen.CHAT, AppScreen.DOWNLOAD),
        AppScreen.DOWNLOAD to listOf(AppScreen.SETTINGS, AppScreen.CHAT)
    )

    fun neighbours(screen: AppScreen): List<AppScreen> = edges[screen].orEmpty()

    /**
     * Shortest path (BFS) from [from] to [to], inclusive of both ends.
     * Returns a single-element list when from == to, and an empty list
     * when no route exists.
     */
    fun shortestPath(from: AppScreen, to: AppScreen): List<AppScreen> {
        if (from == to) return listOf(from)
        val previous = mutableMapOf<AppScreen, AppScreen>()
        val visited = mutableSetOf<AppScreen>()
        val queue = ArrayDeque<AppScreen>()
        queue.add(from)
        visited.add(from)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            for (next in neighbours(current)) {
                if (next in visited) continue
                visited.add(next)
                previous[next] = current
                if (next == to) {
                    // Reconstruct the path backwards.
                    val path = ArrayDeque<AppScreen>()
                    var node: AppScreen? = next
                    while (node != null) {
                        path.addFirst(node)
                        node = previous[node]
                    }
                    return path.toList()
                }
                queue.add(next)
            }
        }
        return emptyList()
    }

    /** The next screen to navigate to on the way from [from] to [to], or null. */
    fun nextHop(from: AppScreen, to: AppScreen): AppScreen? {
        val path = shortestPath(from, to)
        return if (path.size >= 2) path[1] else null
    }

    /** Navigation subgoals for a route, one per hop, for the Planner. */
    fun navigationSubgoals(from: AppScreen, to: AppScreen): List<Subgoal> {
        val path = shortestPath(from, to)
        if (path.size < 2) return emptyList()
        return path.drop(1).mapIndexed { index, screen ->
            Subgoal(
                id = "nav-${index + 1}",
                description = when (screen) {
                    AppScreen.CHAT -> "الانتقال إلى شاشة المحادثة"
                    AppScreen.DOWNLOAD -> "الانتقال إلى شاشة تحميل النماذج"
                    AppScreen.SETTINGS -> "الانتقال إلى شاشة الإعدادات"
                },
                action = AgentAction.Navigate(screen)
            )
        }
    }
}
