package org.touhou.android

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * The layout editor: the board, at the size it will really be, with every button
 * draggable, resizable, fadable and removable.
 *
 * This is the part of "control options" that no default can replace. The shipped
 * layout is one opinion about where a thumb rests; a player with a different grip, a
 * different phone or a controller clipped to the side needs to move a button, and the
 * ports this app is measured against (`kauri-off/th08-rs`, the Switch build menus) all
 * let them.
 *
 * Everything is drawn from [TouchBoard.rect] with the layout applied, so what is
 * dragged here is exactly what the game draws and hit-tests: the preview is not a
 * separate drawing of the board, it is the board's own geometry.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TouchLayoutEditorScreen(
    layout: TouchLayout,
    onLayoutChanged: (TouchLayout) -> Unit,
    onBack: () -> Unit,
    handedness: TouchBoard.Handedness = TouchBoard.defaultHandedness,
    arrowPadSide: TouchBoard.Handedness? = null,
    controlMethod: String = TouchBoard.CONTROL_METHOD_REGULAR,
    buttonSize: Float = 1f,
    showAutoShoot: Boolean = true,
) {
    var selected by remember { mutableStateOf<String?>(null) }
    // Two boards share this editor: the danmaku board every other game uses, and
    // TH07.5's fighter board, whose buttons exist only there. One stored layout
    // carries both sets, so editing one never disturbs the other.
    var th075Board by remember { mutableStateOf(false) }
    // The drag detector lives across recompositions, so it must read the *latest*
    // layout rather than the one it was created with: a stale copy would make every
    // new drag start from where the button used to be.
    val latestLayout by rememberUpdatedState(layout)
    val latestChange by rememberUpdatedState(onLayoutChanged)
    val palette = LocalTouhouPalette.current
    val controls = remember(controlMethod, showAutoShoot, th075Board) {
        if (th075Board) {
            // No auto-shoot to include and no handedness to mirror: TH07.5's board
            // is fixed as drawn, and the pad is one more draggable control.
            TouchBoard.activeControls(controlMethod = TouchBoard.CONTROL_METHOD_TH075)
        } else {
            TouchBoard.activeControls(
                includeAutoShoot = showAutoShoot,
                controlMethod = controlMethod,
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Touch layout", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back to settings",
                        )
                    }
                },
                actions = {
                    if (!layout.isDefault) {
                        TextButton(onClick = { onLayoutChanged(TouchLayout.DEFAULT); selected = null }) {
                            Text("Reset all")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .widthIn(max = 720.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Drag a button where your thumb wants it. Tap one to change its size, " +
                    "fade it, or hide it. The game runs in landscape, so this is the shape " +
                    "the board has there.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !th075Board,
                    onClick = { th075Board = false; selected = null },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    modifier = Modifier.weight(1f),
                    label = { Text("Standard board") },
                )
                SegmentedButton(
                    selected = th075Board,
                    onClick = { th075Board = true; selected = null },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    modifier = Modifier.weight(1f),
                    label = { Text("TH07.5 board") },
                )
            }

            // The board itself.
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                    .border(1.dp, palette.hairline, RoundedCornerShape(16.dp)),
            ) {
                val boardWidth = constraints.maxWidth.toFloat()
                val boardHeight = constraints.maxHeight.toFloat()
                val density = LocalDensity.current

                // The game window, drawn as the 4:3 area a phone letterboxes it to.
                val gameWidth = boardHeight * 4f / 3f
                if (gameWidth < boardWidth) {
                    Box(
                        modifier = Modifier
                            .width(with(density) { gameWidth.toDp() })
                            .height(with(density) { boardHeight.toDp() })
                            .offset { IntOffset(((boardWidth - gameWidth) / 2f).roundToInt(), 0) }
                            .background(Color.Black.copy(alpha = 0.45f)),
                    )
                }

                for (control in controls) {
                    val rect = TouchBoard.rect(
                        control, boardWidth, boardHeight, handedness, buttonSize, arrowPadSide, layout,
                    )
                    val placement = layout.placementOf(control.name)
                    val isSelected = selected == control.name
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(rect[0].roundToInt(), rect[1].roundToInt()) }
                            .size(with(density) { (rect[2] - rect[0]).toDp() })
                            .clip(CircleShape)
                            .background(
                                when {
                                    !placement.visible -> MaterialTheme.colorScheme.surfaceVariant
                                    isSelected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                                    else -> Color.Black.copy(alpha = 0.55f)
                                }
                            )
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else palette.hairline,
                                shape = CircleShape,
                            )
                            .clickable { selected = if (isSelected) null else control.name }
                            .pointerInput(control.name, boardWidth, boardHeight) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    selected = control.name
                                    val base = latestLayout
                                    val current = base.placementOf(control.name)
                                    latestChange(
                                        base.with(
                                            control.name,
                                            current.copy(
                                                dx = current.dx + dragAmount.x / boardWidth,
                                                dy = current.dy + dragAmount.y / boardHeight,
                                            ),
                                        )
                                    )
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = control.label,
                            fontSize = with(density) { ((rect[3] - rect[1]) * 0.34f).toSp() },
                            fontWeight = FontWeight.SemiBold,
                            color = if (placement.visible) Color.White else palette.hairline,
                        )
                    }
                }
            }

            val chosen = selected?.let { name -> controls.firstOrNull { it.name == name } }
            if (chosen != null) {
                val placement = layout.placementOf(chosen.name)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = chosen.label,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = if (chosen.isDpad || chosen.edge != TouchBoard.Edge.NONE) "movement" else "action",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    SliderRow(
                        label = "Size",
                        value = placement.scale,
                        range = TouchLayout.MIN_SCALE..TouchLayout.MAX_SCALE,
                        display = { "%.2fx".format(java.util.Locale.US, it) },
                        onChange = { onLayoutChanged(layout.with(chosen.name, placement.copy(scale = it))) },
                    )
                    SliderRow(
                        label = "Opacity",
                        value = placement.opacity,
                        range = TouchLayout.MIN_OPACITY..1f,
                        display = { "${(it * 100).roundToInt()}%" },
                        onChange = { onLayoutChanged(layout.with(chosen.name, placement.copy(opacity = it))) },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Show this button", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = placement.visible,
                            onCheckedChange = {
                                onLayoutChanged(layout.with(chosen.name, placement.copy(visible = it)))
                            },
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                onLayoutChanged(layout.with(chosen.name, TouchLayout.Placement()))
                            },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Reset this button")
                        }
                    }
                }
            } else {
                Text(
                    text = "Tap a button to change it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text = if (layout.isDefault) {
                    "This is the shipped layout. Nothing is stored until you move, resize or " +
                        "hide a button."
                } else {
                    "Changed: " + layout.changedNames().joinToString(", ")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

/** One labelled slider; [display] is what the value reads as on the right. */
@Composable
private fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: (Float) -> String,
    onChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                display(value),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
