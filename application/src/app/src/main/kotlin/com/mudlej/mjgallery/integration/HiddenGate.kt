package com.mudlej.mjgallery.integration

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavKey
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.HiddenKey
import com.mudlej.mjgallery.navigation.RootKey

internal fun MutableList<NavKey>.dropLockedHidden(access: HiddenAccess) {
    val index = indexOf(HiddenKey)
    if (index > 0 && !access.unlocked.value) while (size > index) removeAt(lastIndex)
}

@Composable
internal fun hiddenGate(
    access: HiddenAccess,
    activity: ComponentActivity,
    navigation: NavigationTransitionOwner,
    backStack: List<NavKey>,
    onClosed: () -> Unit,
): Boolean {
    val unlocked by access.unlocked.collectAsState()
    val open by access.openRequested.collectAsState()
    LaunchedEffect(open) {
        if (!open) return@LaunchedEffect
        access.openConsumed()
        if (navigation.state.shown == listOf(RootKey(RootDestination.TRASH))) navigation.push(HiddenKey) else access.close()
    }
    val hiddenIndex = navigation.state.shown.indexOf(HiddenKey)
    LaunchedEffect(unlocked, hiddenIndex) { if (!unlocked && hiddenIndex > 0) navigation.popTo(hiddenIndex - 1) }
    val inStack = HiddenKey in backStack
    var wasInStack by remember { mutableStateOf(inStack) }
    LaunchedEffect(inStack) {
        if (wasInStack && !inStack) {
            access.close()
            onClosed()
        }
        wasInStack = inStack
    }
    HiddenSecureWindow(activity, unlocked || inStack)
    return unlocked
}
