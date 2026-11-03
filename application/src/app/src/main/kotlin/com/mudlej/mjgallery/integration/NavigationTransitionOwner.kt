package com.mudlej.mjgallery.integration

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.RootKey

internal enum class NavigationPhase { ANIMATING, PREDICTIVE, CANCELLING, DRAGGING, SETTLING, PERSISTING, REMOVING }

internal data class NavigationTransition(
    val id: Long,
    val from: List<AppNavKey>,
    val to: List<AppNavKey>,
    val kind: RouteMotionKind,
    val phase: NavigationPhase,
    val swipe: Boolean = false,
    val beforeCommit: Boolean = false,
)

internal data class NavigationTransitionState(
    val committed: List<AppNavKey>,
    val transition: NavigationTransition? = null,
    val queuedPush: AppNavKey? = null,
) {
    val shown: List<AppNavKey>
        get() = transition?.let {
            if (it.swipe && it.phase in setOf(NavigationPhase.DRAGGING, NavigationPhase.SETTLING)) it.from else it.to
        } ?: committed
}

internal class NavigationTransitionOwner(
    initial: List<AppNavKey>,
    private val submit: (NavigationRequest, (Boolean) -> Unit) -> Unit,
) {
    var state by mutableStateOf(NavigationTransitionState(initial.toList()))
        private set
    private var nextId = 0L
    private var popCompletion: ((Boolean) -> Unit)? = null
    private var awaitingRequest: Long? = null

    fun push(route: AppNavKey) {
        val transition = state.transition
        val settledSwipe = transition?.swipe == true && transition.phase == NavigationPhase.PERSISTING
        if ((transition?.swipe != true || settledSwipe) &&
            (transition?.beforeCommit == true || transition?.phase == NavigationPhase.REMOVING)) {
            if (transition.phase != NavigationPhase.CANCELLING) state = state.copy(queuedPush = route)
            return
        }
        val stack = state.shown + route
        if (runCatching { NavigationRequest(stack) }.isSuccess) request(stack)
    }

    fun selectRoot(root: RootDestination) {
        if (state.shown.size != 1) return
        if (state.committed.singleOrNull() == RootKey(root) && state.transition == null && awaitingRequest == null) return
        request(listOf(RootKey(root)))
    }

    fun popTo(index: Int, completed: ((Boolean) -> Unit)? = null) {
        val shown = state.shown
        if (index !in 0 until shown.lastIndex) { completed?.invoke(false); return }
        supersede()
        popCompletion = completed
        state = state.copy(transition = NavigationTransition(
            ++nextId, shown, shown.take(index + 1), RouteMotionKind.POP,
            NavigationPhase.ANIMATING, beforeCommit = true,
        ))
    }

    fun beginPredictive(): Long? {
        val shown = state.shown
        if (shown.size < 2 || state.transition?.phase == NavigationPhase.PERSISTING) return null
        supersede()
        val transition = NavigationTransition(++nextId, shown, shown.dropLast(1), RouteMotionKind.POP,
            NavigationPhase.PREDICTIVE, beforeCommit = true)
        state = state.copy(transition = transition)
        return transition.id
    }

    fun endPredictive(id: Long, committed: Boolean) {
        val transition = state.transition?.takeIf { it.id == id && it.phase == NavigationPhase.PREDICTIVE } ?: return
        state = state.copy(
            transition = transition.copy(phase = if (committed) NavigationPhase.ANIMATING else NavigationPhase.CANCELLING),
            queuedPush = state.queuedPush.takeIf { committed },
        )
    }

    fun beginSwipe(): Long? {
        if (state.committed.size != 1 || state.transition != null || awaitingRequest != null) return null
        val transition = NavigationTransition(++nextId, state.committed, state.committed, RouteMotionKind.FORWARD,
            NavigationPhase.DRAGGING, swipe = true, beforeCommit = true)
        state = state.copy(transition = transition)
        return transition.id
    }

    fun releaseSwipe(id: Long, target: RootDestination?): Boolean {
        val transition = state.transition?.takeIf { it.id == id && it.phase == NavigationPhase.DRAGGING } ?: return false
        val to = target?.let { listOf(RootKey(it)) } ?: transition.from
        state = state.copy(transition = transition.copy(to = to, phase = NavigationPhase.SETTLING))
        return true
    }

    fun regrabSwipe(id: Long): Boolean {
        val transition = state.transition
            ?.takeIf { it.id == id && it.swipe && it.phase == NavigationPhase.SETTLING } ?: return false
        state = state.copy(transition = transition.copy(to = transition.from, phase = NavigationPhase.DRAGGING))
        return true
    }

    fun isCurrent(id: Long): Boolean = state.transition?.id == id

    fun animationFinished(id: Long) {
        val transition = state.transition?.takeIf { it.id == id } ?: return
        when (transition.phase) {
            NavigationPhase.CANCELLING -> state = state.copy(transition = null, queuedPush = null)
            NavigationPhase.ANIMATING, NavigationPhase.SETTLING -> {
                if (transition.beforeCommit && transition.to != transition.from) commit(transition)
                else state = state.copy(transition = null)
            }
            else -> Unit
        }
    }

    fun compositionApplied(stack: List<AppNavKey>) {
        val transition = state.transition ?: return
        if (transition.phase != NavigationPhase.REMOVING || stack != transition.to) return
        val queued = state.queuedPush
        state = state.copy(transition = null, queuedPush = null)
        if (queued != null) push(queued)
    }

    fun accept(stack: List<AppNavKey>) {
        val transition = state.transition
        if (transition?.phase == NavigationPhase.PERSISTING && transition.to == stack) {
            state = state.copy(committed = stack.toList(), transition = transition.copy(phase = NavigationPhase.REMOVING))
            return
        }
        if (state.committed == stack) return
        if (transition != null && transition.beforeCommit && transition.phase != NavigationPhase.PERSISTING) {
            state = state.copy(committed = stack.toList())
            return
        }
        val from = state.shown
        val kind = routeMotionKind(from, stack)
        state = NavigationTransitionState(stack.toList(), kind?.let {
            NavigationTransition(++nextId, from, stack.toList(), it, NavigationPhase.ANIMATING)
        })
    }

    private fun commit(transition: NavigationTransition) {
        state = state.copy(transition = transition.copy(phase = NavigationPhase.PERSISTING))
        awaitingRequest = transition.id
        submit(NavigationRequest(transition.to)) { accepted ->
            if (awaitingRequest == transition.id) awaitingRequest = null
            if (!isCurrent(transition.id)) return@submit
            val completed = popCompletion
            popCompletion = null
            if (!accepted) state = state.copy(transition = null, queuedPush = null)
            completed?.invoke(accepted)
        }
    }

    private fun request(stack: List<AppNavKey>) {
        supersede()
        val id = ++nextId
        awaitingRequest = id
        submit(NavigationRequest(stack)) {
            if (awaitingRequest == id) awaitingRequest = null
        }
    }

    private fun supersede() {
        val completed = popCompletion
        popCompletion = null
        state = state.copy(transition = null, queuedPush = null)
        completed?.invoke(false)
    }
}
