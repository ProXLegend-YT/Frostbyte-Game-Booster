package com.frostbyte.gamebooster.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.frostbyte.gamebooster.data.ClickTarget
import com.frostbyte.gamebooster.data.ClickerStore
import com.frostbyte.gamebooster.data.MultiClickerStore
import com.frostbyte.gamebooster.data.Prefs
import com.frostbyte.gamebooster.service.ClickerService
import com.frostbyte.gamebooster.service.RootDigitizer
import com.frostbyte.gamebooster.system.Perms
import com.frostbyte.gamebooster.ui.theme.Frost

@Composable
fun AutoClickerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val resume = rememberResumeTick()
    var version by remember { mutableIntStateOf(0) }
    val a11y = remember(resume) { Perms.accessibility(context) }
    val controlsOn = remember(resume, version) { ClickerService.controlsVisible() }
    val battOk = remember(resume) { Perms.batteryUnrestricted(context) }
    val lastExit = remember(resume, version) { Prefs.lastExit(context) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TextButton(onClick = onBack) { Text("\u2039 Back", color = Frost.Cyan) }
        Text("Auto Clicker", color = Frost.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("Tap the Reconnect button for you", color = Frost.Cyan, fontSize = 13.sp)

        GlassCard(Modifier.fillMaxWidth()) {
            Text(
                "Two clickers you place anywhere on screen. Each one either repeats every N seconds, or taps N seconds after your " +
                    "internet comes back (perfect for Roblox's Reconnect button). It only taps the points you set and cannot read your screen. " +
                    "Check the game's own rules before using automation.",
                color = Frost.Muted, fontSize = 12.sp, modifier = Modifier.padding(14.dp),
            )
        }

        if (!a11y) {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text("Step 1: switch it on", color = Frost.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Android only lets apps tap the screen through an accessibility service. Open Accessibility settings, " +
                            "find Installed apps (or Downloaded apps), tap FrostByte Auto Clicker and turn it on. " +
                            "If the switch is greyed out on a newer Android: App info > menu (\u22EE) > Allow restricted settings.",
                        color = Frost.Muted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp),
                    )
                    Button(
                        onClick = { Perms.openAccessibility(context) },
                        colors = ButtonDefaults.buttonColors(containerColor = Frost.Cyan, contentColor = Frost.Bg),
                    ) { Text("Open Accessibility settings", fontWeight = FontWeight.Bold) }
                }
            }
        } else {
            Text("\u2713 Auto Clicker service is on", color = Frost.Good, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }

        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Keep it from disappearing", color = Frost.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Heavy games (Roblox) can make Android close background apps to free memory. While the controls are on, " +
                        "FrostByte shows a small notification that protects the clicker, and if Android still restarts it, the " +
                        "controls, markers and taps come back by themselves.",
                    color = Frost.Muted, fontSize = 12.sp,
                )
                if (battOk) {
                    Text("\u2713 Battery optimisation is off for FrostByte", color = Frost.Good, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                } else {
                    Text("Battery optimisation is ON: Android may stop the clicker in the background.", color = Frost.Warm, fontSize = 12.sp)
                    Button(
                        onClick = { Perms.requestIgnoreBattery(context) },
                        colors = ButtonDefaults.buttonColors(containerColor = Frost.Cyan, contentColor = Frost.Bg),
                    ) { Text("Allow running in background", fontWeight = FontWeight.Bold) }
                }
                if (lastExit.isNotBlank()) {
                    Text("Last time FrostByte was stopped: $lastExit", color = Frost.Muted, fontSize = 11.sp)
                }
            }
        }

        FishingCard()

        for (i in 0 until ClickerStore.COUNT) {
            ClickerCard(i, version) {
                version++
                ClickerService.instance?.refreshMarkers()
            }
        }

        MultiTargetsCard(a11y, version) { version++ }

        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Step 2: place and run", color = Frost.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Tap Show controls, open your game, drag the numbered circles onto the buttons you want tapped, then press \u25B6. " +
                        "\u270E edit positions \u00B7 \uD83D\uDEE1 touch shield (blocks ghost touches everywhere except the one tile " +
                        "around the button being pressed; with the shield on, hold a button or marker 0.8s to use it, or hold " +
                        "the lock pill 5s (or Volume Down 3s with the root guard) to turn the shield off) \u00B7 \u2715 close.",
                    color = Frost.Muted, fontSize = 12.sp,
                )
                Text(
                    "Overnight AFK tips: press the power button so the display sleeps, and set Display timeout short (15-30s) so a " +
                        "ghost wake goes back to dark fast. If Android restarts the clicker mid-night, FrostByte brings the shield " +
                        "and taps back automatically.",
                    color = Frost.Muted, fontSize = 12.sp,
                )
                if (a11y) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { ClickerService.instance?.showControls(); version++ },
                            colors = ButtonDefaults.buttonColors(containerColor = Frost.Cyan, contentColor = Frost.Bg),
                        ) { Text(if (controlsOn) "Refresh controls" else "Show controls", fontWeight = FontWeight.Bold) }
                        if (controlsOn) {
                            OutlinedButton(onClick = { ClickerService.instance?.hideAll(); version++ }) {
                                Text("Hide", color = Frost.Critical)
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { ClickerService.instance?.testTap(0) }) { Text("Test 1 (3s)", color = Frost.Cyan, fontSize = 12.sp) }
                        OutlinedButton(onClick = { ClickerService.instance?.testTap(1) }) { Text("Test 2 (3s)", color = Frost.Cyan, fontSize = 12.sp) }
                    }
                    OutlinedButton(onClick = { ClickerService.instance?.dismissStuckPopup() }) {
                        Text("Dismiss stuck popup (Back)", color = Frost.Cyan, fontSize = 12.sp)
                    }
                    var autoShield by remember { mutableStateOf(Prefs.autoShieldOnStop(context)) }
                    var clearOnStop by remember { mutableStateOf(Prefs.clearPopupOnStop(context)) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Re-arm shield when stopping", color = Frost.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("Turns the touch shield back on when you press \u23F8 so a ghost tap can't restart the loop.",
                                color = Frost.Muted, fontSize = 11.sp)
                        }
                        Switch(
                            checked = autoShield,
                            onCheckedChange = { autoShield = it; Prefs.setAutoShieldOnStop(context, it) },
                            colors = SwitchDefaults.colors(checkedThumbColor = Frost.Bg, checkedTrackColor = Frost.Cyan),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Send Back when stopping", color = Frost.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("Clears a fishing popup that got stuck, so you don't have to respawn.",
                                color = Frost.Muted, fontSize = 11.sp)
                        }
                        Switch(
                            checked = clearOnStop,
                            onCheckedChange = { clearOnStop = it; Prefs.setClearPopupOnStop(context, it) },
                            colors = SwitchDefaults.colors(checkedThumbColor = Frost.Bg, checkedTrackColor = Frost.Cyan),
                        )
                    }
                    var rootGuard by remember { mutableStateOf(Prefs.rootGhostGuard(context)) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Root ghost-touch guard (Magisk)", color = Frost.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("Switches the physical touchscreen off while the shield is on \u2014 blocks hardware ghost touches completely. Hold Volume Down 3s to unlock and restore touch.",
                                color = Frost.Muted, fontSize = 11.sp)
                        }
                        Switch(
                            checked = rootGuard,
                            onCheckedChange = { rootGuard = it; ClickerService.instance?.setRootGuard(it) ?: Prefs.setRootGhostGuard(context, it) },
                            colors = SwitchDefaults.colors(checkedThumbColor = Frost.Bg, checkedTrackColor = Frost.Cyan),
                        )
                    }
                    if (RootDigitizer.RootGuardArmed.get(context)) {
                        OutlinedButton(onClick = {
                            Thread { RootDigitizer.restore(); RootDigitizer.RootGuardArmed.set(context, false) }.start()
                            version++
                        }) { Text("Restore touchscreen now", color = Frost.Good, fontSize = 12.sp) }
                    }
                } else {
                    Text("Switch the service on first (Step 1).", color = Frost.Warm, fontSize = 12.sp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ClickerCard(index: Int, version: Int, onChanged: () -> Unit) {
    val context = LocalContext.current
    var t by remember(version) { mutableStateOf(ClickerStore.get(context, index)) }
    var secs by remember(t.mode, version) { mutableFloatStateOf(t.seconds.toFloat()) }
    val netMode = t.mode == ClickTarget.MODE_NETWORK
    val range = if (netMode) 1f..60f else 5f..600f

    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Clicker ${index + 1}", color = Frost.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (t.placed) "Position: X ${t.x} \u00B7 Y ${t.y}" else "Not placed yet (use Show controls)",
                        color = Frost.Muted, fontSize = 11.sp,
                    )
                }
                Switch(
                    checked = t.enabled,
                    onCheckedChange = { ClickerStore.setEnabled(context, index, it); t = ClickerStore.get(context, index); onChanged() },
                    colors = SwitchDefaults.colors(checkedThumbColor = Frost.Bg, checkedTrackColor = Frost.Cyan),
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = netMode,
                    onClick = { ClickerStore.setMode(context, index, ClickTarget.MODE_NETWORK); t = ClickerStore.get(context, index) },
                    label = { Text("After internet returns", fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(labelColor = Frost.Text, selectedContainerColor = Frost.Cyan, selectedLabelColor = Frost.Bg),
                )
                FilterChip(
                    selected = !netMode,
                    onClick = { ClickerStore.setMode(context, index, ClickTarget.MODE_REPEAT); t = ClickerStore.get(context, index) },
                    label = { Text("Repeat", fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(labelColor = Frost.Text, selectedContainerColor = Frost.Cyan, selectedLabelColor = Frost.Bg),
                )
            }
            Text(
                if (netMode) "Taps ${secs.toInt()} s after Wi-Fi/data comes back" else "Taps every ${secs.toInt()} s",
                color = Frost.Text, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp),
            )
            Slider(
                value = secs.coerceIn(range.start, range.endInclusive),
                onValueChange = { secs = it },
                onValueChangeFinished = {
                    ClickerStore.setSeconds(context, index, t.mode, secs.toInt())
                    t = ClickerStore.get(context, index)
                },
                valueRange = range,
                colors = SliderDefaults.colors(thumbColor = Frost.Cyan, activeTrackColor = Frost.Cyan, inactiveTrackColor = Frost.CardEdge),
            )
        }
    }
}


/**
 * Multi Targets Mode: unlike the two fixed clickers above, this is an open-ended list of tap points you build
 * on screen with the floating bar's + button. This card is the in-app control centre: switch it on/off,
 * see how many targets you've placed, tune each one's speed without opening the game, and read how the
 * floating bar works.
 */
@Composable
private fun MultiTargetsCard(a11y: Boolean, version: Int, onChanged: () -> Unit) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    val on = remember(version) { ClickerService.instance?.multi?.barVisible ?: false }
    val count = remember(version) { MultiClickerStore.count(context) }
    val shieldOn = remember(version) { ClickerService.instance?.hasShield() ?: false }

    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Multi Targets Mode", color = Frost.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        if (count > 0) {
                            Box(
                                Modifier.clip(RoundedCornerShape(50)).background(Frost.Cyan).padding(horizontal = 7.dp, vertical = 2.dp),
                            ) { Text("$count", color = Frost.Bg, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                    Text(
                        "As many tap points as you want, each with its own speed \u2014 not just the two fixed clickers above",
                        color = Frost.Muted, fontSize = 11.sp,
                    )
                }
                Switch(
                    checked = on,
                    enabled = a11y,
                    onCheckedChange = { checked ->
                        val svc = ClickerService.instance
                        if (checked) svc?.multi?.show() else svc?.multi?.hide()
                        onChanged()
                    },
                    colors = SwitchDefaults.colors(checkedThumbColor = Frost.Bg, checkedTrackColor = Frost.Cyan),
                )
            }

            if (!a11y) {
                Text("Switch the Auto Clicker service on first (Step 1 above).", color = Frost.Warm, fontSize = 12.sp)
            } else if (on) {
                Text(
                    "\u2795 add a target \u00B7 \u270E drag to move / tap a target to set its speed \u00B7 \uD83D\uDDD1 tap a target to remove it \u00B7 " +
                        "\u2699 default speed for new targets \u00B7 \uD83D\uDEE1 ghost-touch shield (" + (if (shieldOn) "on" else "off") + ") \u00B7 \u2715 close",
                    color = Frost.Muted, fontSize = 11.sp,
                )
            }

            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "\u2039 Hide configurations" else "Manage configurations \u203A", color = Frost.Cyan, fontSize = 12.sp)
            }

            if (expanded) {
                if (count == 0) {
                    Text("No targets yet. Switch Multi Targets Mode on and tap \u2795 on the floating bar.", color = Frost.Muted, fontSize = 12.sp)
                } else {
                    MultiClickerStore.all(context).forEachIndexed { i, t ->
                        MultiTargetRow(i + 1, t.id, version, onChanged)
                    }
                }
                OutlinedButton(onClick = { MultiClickerStore.clearAll(context); ClickerService.instance?.multi?.refreshMarkers(); onChanged() }) {
                    Text("Remove all targets", color = Frost.Critical, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun MultiTargetRow(label: Int, id: Int, version: Int, onChanged: () -> Unit) {
    val context = LocalContext.current
    var t by remember(version, id) { mutableStateOf(MultiClickerStore.get(context, id)) }
    var delaySec by remember(version, id) { mutableFloatStateOf(t.delayMs / 1000f) }
    var holdMs by remember(version, id) { mutableFloatStateOf(t.holdMs.toFloat()) }

    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Target $label", color = Frost.Text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (t.placed) "Position: X ${t.x} \u00B7 Y ${t.y}" else "Not placed yet \u2014 drag it in-game first",
                    color = Frost.Muted, fontSize = 11.sp,
                )
            }
            TextButton(onClick = {
                MultiClickerStore.remove(context, id)
                ClickerService.instance?.multi?.refreshMarkers()
                onChanged()
            }) { Text("Delete", color = Frost.Critical, fontSize = 12.sp) }
        }
        Text(
            "Taps every %.2f s \u00B7 holds for ${holdMs.toInt()} ms".format(delaySec),
            color = Frost.Text, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp),
        )
        Slider(
            value = delaySec.coerceIn(0.02f, 10f),
            onValueChange = { delaySec = it },
            onValueChangeFinished = {
                MultiClickerStore.setDelay(context, id, (delaySec * 1000).toLong())
                t = MultiClickerStore.get(context, id)
            },
            valueRange = 0.02f..10f,
            colors = SliderDefaults.colors(thumbColor = Frost.Cyan, activeTrackColor = Frost.Cyan, inactiveTrackColor = Frost.CardEdge),
        )
    }
}

/** Hold key + fast-tap key loop (made for fishing minigames: hold to cast, tap fast to reel, repeat). */
@Composable
private fun FishingCard() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(Prefs.fishMode(context)) }
    var hold by remember { mutableFloatStateOf(Prefs.fishHoldMs(context) / 1000f) }
    var wait by remember { mutableFloatStateOf(Prefs.fishWaitMs(context) / 1000f) }
    var rate by remember { mutableFloatStateOf(Prefs.fishRate(context).toFloat()) }
    var burst by remember { mutableFloatStateOf(Prefs.fishBurstMs(context) / 1000f) }
    var pause by remember { mutableFloatStateOf(Prefs.fishPauseMs(context) / 1000f) }
    var dismiss by remember { mutableStateOf(Prefs.fishDismiss(context)) }
    var dismissX by remember { mutableFloatStateOf(Prefs.fishDismissX(context).toFloat()) }
    var dismissY by remember { mutableFloatStateOf(Prefs.fishDismissY(context).toFloat()) }
    var dismissTaps by remember { mutableFloatStateOf(Prefs.fishDismissTaps(context).toFloat()) }
    var dismissDelay by remember { mutableFloatStateOf(Prefs.fishDismissDelayMs(context) / 1000f) }

    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Fishing loop (hold + fast tap)", color = Frost.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Clicker 1 is your HOLD key (cast). Clicker 2 is your FAST-TAP key (reel). Turn both clickers on, drag " +
                            "marker 1 onto the cast button and marker 2 onto the reel button, then press \u25B6 on the bar. " +
                            "It holds, waits, taps fast, pauses, and repeats until you press \u25A0. The shield stays up over the " +
                            "rest of the screen while it works, and timing changes apply from the next cast.",
                        color = Frost.Muted, fontSize = 11.sp,
                    )
                }
                Switch(
                    checked = on,
                    onCheckedChange = { on = it; Prefs.setFishMode(context, it) },
                    colors = SwitchDefaults.colors(checkedThumbColor = Frost.Bg, checkedTrackColor = Frost.Cyan),
                )
            }
            if (on) {
                FishSlider("Hold the cast key for", "%.1f s".format(hold), hold, 0.2f..5f, 47) {
                    hold = it; Prefs.setFishHoldMs(context, (it * 1000).toInt())
                }
                FishSlider("Wait after letting go (until the tap prompt shows)", "%.0f s".format(wait), wait, 0f..20f, 19) {
                    wait = it; Prefs.setFishWaitMs(context, (it * 1000).toInt())
                }
                FishSlider("Fast-tap speed", "${rate.toInt()} taps per second", rate, 2f..15f, 12) {
                    rate = it; Prefs.setFishRate(context, it.toInt())
                }
                FishSlider("Keep tapping for", "%.0f s".format(burst), burst, 1f..30f, 28) {
                    burst = it; Prefs.setFishBurstMs(context, (it * 1000).toInt())
                }
                FishSlider("Pause before the next cast", "%.0f s".format(pause), pause, 0f..20f, 19) {
                    pause = it; Prefs.setFishPauseMs(context, (it * 1000).toInt())
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Tap away the catch popup", color = Frost.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Steal an Egg shows a catch screen after reeling. Tapping it clears the popup so the next cast fires.",
                            color = Frost.Muted, fontSize = 11.sp,
                        )
                    }
                    Switch(
                        checked = dismiss,
                        onCheckedChange = { dismiss = it; Prefs.setFishDismiss(context, it) },
                        colors = SwitchDefaults.colors(checkedThumbColor = Frost.Bg, checkedTrackColor = Frost.Cyan),
                    )
                }
                if (dismiss) {
                    FishSlider("Popup tap X (left to right)", "${dismissX.toInt()}%", dismissX, 10f..90f, 16) {
                        dismissX = it; Prefs.setFishDismissX(context, it.toInt())
                    }
                    FishSlider("Popup tap Y (top to bottom)", "${dismissY.toInt()}%", dismissY, 10f..90f, 16) {
                        dismissY = it; Prefs.setFishDismissY(context, it.toInt())
                    }
                    FishSlider("Wait for catch popup", "%.1f s".format(dismissDelay), dismissDelay, 0f..3f, 5) {
                        dismissDelay = it; Prefs.setFishDismissDelayMs(context, (it * 1000).toInt())
                    }
                    FishSlider("Taps to dismiss", "${dismissTaps.toInt()}", dismissTaps, 1f..3f, 1) {
                        dismissTaps = it; Prefs.setFishDismissTaps(context, it.toInt())
                    }
                }
                Text(
                    "Tip: if a catch popup ever gets stuck, shorten 'Keep tapping for' so taps stop as soon as the reel finishes, or turn off the dismiss tap. Games may not allow automation: use it at your own risk.",
                    color = Frost.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun FishSlider(label: String, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, onDone: (Float) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value) }
    Text("$label: $valueText", color = Frost.Text, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    Slider(
        value = v,
        onValueChange = { v = it; onDone(it) },
        valueRange = range,
        steps = steps,
        colors = SliderDefaults.colors(thumbColor = Frost.Cyan, activeTrackColor = Frost.Cyan, inactiveTrackColor = Frost.CardEdge),
    )
}
