package dev.wadackel.limenty.terminal

import android.content.Context
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.core.input.Gesture
import dev.wadackel.limenty.core.input.GestureBehaviour
import dev.wadackel.limenty.core.input.GestureBindings
import dev.wadackel.limenty.core.input.KeyStep
import dev.wadackel.limenty.core.input.TerminalInputEvent
import dev.wadackel.limenty.core.input.TerminalKey
import dev.wadackel.limenty.core.session.SessionId
import dev.wadackel.limenty.core.session.TerminalSession
import dev.wadackel.limenty.core.transport.ConnectionConfig
import dev.wadackel.limenty.core.transport.ConnectionState
import dev.wadackel.limenty.core.transport.TerminalTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A swipe bound to Scroll reaches the remote as wheel events, sideways as well as up and down.
 *
 * What is checked is the bytes, because they are all the remote gets: the button says which way,
 * and the cell says which of the things on its screen should move.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w673dp-h841dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SwipeScrollTest {
    private data class Wheel(val button: Int, val column: Int, val row: Int)

    private val reports = mutableListOf<Wheel>()
    private val keys = mutableListOf<TerminalInputEvent>()

    private fun view(
        bindings: GestureBindings = GestureBindings.Initial,
        mouse: Boolean = true,
    ): TerminalView = TerminalView(ApplicationProvider.getApplicationContext<Context>()).apply {
        session = offlineSession().also { if (mouse) it.emulator.write("\u001B[?1002h\u001B[?1006h".toByteArray()) }
        gestures = bindings
        onInputEvents = { keys += it }
        onMouseReport = { bytes ->
            val (button, column, row) = SGR.matchEntire(String(bytes, Charsets.US_ASCII))!!.destructured
            reports += Wheel(button.toInt(), column.toInt(), row.toInt())
        }
        measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY),
        )
        layout(0, 0, WIDTH, HEIGHT)
    }

    /** One finger down at [from], through each point in turn, and up at the last. */
    private fun drag(target: TerminalView, from: Pair<Float, Float>, vararg through: Pair<Float, Float>) {
        var time = DOWN_AT
        fun dispatch(action: Int, at: Pair<Float, Float>) {
            val event = MotionEvent.obtain(DOWN_AT, time, action, at.first, at.second, 0)
            target.onTouchEvent(event)
            event.recycle()
            time += FRAME_MILLIS
        }
        dispatch(MotionEvent.ACTION_DOWN, from)
        through.forEach { dispatch(MotionEvent.ACTION_MOVE, it) }
        dispatch(MotionEvent.ACTION_UP, through.last())
    }

    /** One finger from [down] to [joined], where a second lands beside it, then both across to [to]. */
    private fun twoFingerDrag(target: TerminalView, down: Pair<Float, Float>, joined: Pair<Float, Float>, to: Pair<Float, Float>) {
        var time = DOWN_AT
        fun dispatch(action: Int, at: Pair<Float, Float>, pointers: Int) {
            val properties = Array(pointers) { index -> MotionEvent.PointerProperties().apply { id = index } }
            val coords = Array(pointers) { index ->
                MotionEvent.PointerCoords().apply {
                    x = at.first + index * SECOND_FINGER_GAP
                    y = at.second
                }
            }
            val event = MotionEvent.obtain(DOWN_AT, time, action, pointers, properties, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
            target.onTouchEvent(event)
            event.recycle()
            time += FRAME_MILLIS
        }
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        dispatch(MotionEvent.ACTION_DOWN, down, 1)
        dispatch(MotionEvent.ACTION_MOVE, joined, 1)
        dispatch(MotionEvent.ACTION_POINTER_DOWN or second, joined, 2)
        dispatch(MotionEvent.ACTION_MOVE, to, 2)
        dispatch(MotionEvent.ACTION_POINTER_UP or second, to, 2)
        dispatch(MotionEvent.ACTION_UP, to, 1)
    }

    /** The middle of a cell, so a drag of whole cells never lands on a rounding edge. */
    private fun TerminalView.cell(column: Float, row: Float) = (column + 0.5f) * metrics.cellWidth to (row + 0.5f) * metrics.cellHeight

    private fun key(key: TerminalKey) = GestureBehaviour.SendKeys(listOf(KeyStep.Press(key = key)))

    @Test
    fun aSwipeLeftScrollsRightOneStepForEachCellTheFingerCrosses() {
        val target = view()

        drag(target, target.cell(20f, 3f), target.cell(15f, 3f), target.cell(9.9f, 3f))

        assertThat(reports.map { it.button }).isEqualTo(List(10) { WHEEL_RIGHT })
    }

    @Test
    fun aSwipeRightScrollsLeft() {
        val target = view()

        drag(target, target.cell(5f, 3f), target.cell(10f, 3f), target.cell(15.1f, 3f))

        assertThat(reports.map { it.button }).isEqualTo(List(10) { WHEEL_LEFT })
    }

    @Test
    fun aFlickThatCrossesManyCellsInOneFrameSendsAStepForEveryOne() {
        val target = view()

        drag(target, target.cell(22f, 3f), target.cell(1.9f, 3f))

        assertThat(reports).hasSize(20)
    }

    @Test
    fun aSidewaysScrollStaysOnTheCellItStartedOnWhenTheFingerDrifts() {
        val target = view()

        drag(target, target.cell(20f, 2f), target.cell(15f, 2.5f), target.cell(12f, 5f), target.cell(9.9f, 6f))

        assertThat(reports.toSet()).containsExactly(Wheel(WHEEL_RIGHT, column = 21, row = 3))
        assertThat(reports).hasSize(10)
    }

    @Test
    fun aVerticalScrollSendsNothingSidewaysWhenTheFingerWobbles() {
        val target = view()

        drag(target, target.cell(10f, 1f), target.cell(10f, 3f), target.cell(6f, 3.5f), target.cell(6f, 5.1f))

        assertThat(reports.map { it.button }).isEqualTo(List(4) { WHEEL_UP })
    }

    @Test
    fun aVerticalScrollDoesNotFireTheKeyBoundToASidewaysSwipe() {
        val target = view(GestureBindings.Initial.with(Gesture.SwipeLeft, key(TerminalKey.Tab)))

        drag(target, target.cell(10f, 1f), target.cell(10f, 3f), target.cell(6f, 3.5f))

        assertThat(keys).isEmpty()
    }

    /** With the axis held, a frame can move purely across it, which is a step in neither direction. */
    @Test
    fun aFrameThatOnlyMovesAcrossTheDragDoesNotCountAsTheOppositeSwipe() {
        val target = view(GestureBindings.Initial.with(Gesture.SwipeDown, key(TerminalKey.Tab)))

        drag(target, target.cell(10f, 6f), target.cell(10f, 4f), target.cell(6f, 4f))

        assertThat(keys).isEmpty()
    }

    /** The first finger has already wobbled downwards, which must not make the two-finger swipe vertical. */
    @Test
    fun aTwoFingerSwipeBoundToScrollGoesSidewaysAsWell() {
        val target = view(GestureBindings.Initial.with(Gesture.TwoFingerSwipeLeft, GestureBehaviour.Scroll))

        twoFingerDrag(target, target.cell(20f, 2f), target.cell(20f, 4f), target.cell(9.9f, 4f))

        assertThat(reports.filter { it.button != WHEEL_UP }).isEqualTo(List(10) { Wheel(WHEEL_RIGHT, column = 21, row = 3) })
    }

    @Test
    fun aSidewaysSwipeDoesNothingWhenTheRemoteDoesNotListenToTheMouse() {
        val target = view(mouse = false)
        repeat(40) { target.session!!.emulator.write("line$it\r\n".toByteArray()) }

        drag(target, target.cell(20f, 2f), target.cell(15f, 3f), target.cell(9.9f, 5f))

        assertThat(reports).isEmpty()
        assertThat(target.session!!.scrollOffset.value).isEqualTo(0)
    }

    private fun offlineSession(): TerminalSession = TerminalSession(
        id = SessionId("swipe-test"),
        hostId = "test",
        hostName = "test",
        transport = NullTransport(),
        columns = 40,
        rows = 12,
        parentScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )

    private class NullTransport : TerminalTransport {
        override val state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
        override val output: Flow<ByteArray> = emptyFlow()
        override suspend fun connect(config: ConnectionConfig) = Unit
        override suspend fun write(data: ByteArray) = Unit
        override suspend fun resize(columns: Int, rows: Int, widthPx: Int, heightPx: Int) = Unit
        override suspend fun disconnect() = Unit
    }

    private companion object {
        const val WIDTH = 900
        const val HEIGHT = 700
        const val DOWN_AT = 1_000L
        const val FRAME_MILLIS = 16L
        const val SECOND_FINGER_GAP = 120f
        const val WHEEL_UP = 64
        const val WHEEL_LEFT = 66
        const val WHEEL_RIGHT = 67
        val SGR = Regex("\u001B\\[<(\\d+);(\\d+);(\\d+)M")
    }
}
