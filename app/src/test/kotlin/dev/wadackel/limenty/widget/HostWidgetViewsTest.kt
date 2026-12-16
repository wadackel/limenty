package dev.wadackel.limenty.widget

import android.app.Application
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The widget's faces as the launcher inflates them, given fixed content. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class HostWidgetViewsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private val devbox = WidgetHost("id-devbox", "devbox", "ada@devbox", connected = true)
    private val nas = WidgetHost("id-nas", "nas", "admin@nas", connected = false)

    private fun inflate(layout: WidgetLayout, content: WidgetContent): View = HostWidgetViews.build(context, appWidgetId = 1, layout, content)
        .apply(context, FrameLayout(context))
        .also { it.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY)) }

    // Robolectric does not fill the collection, so the rows are built the way the collection gets them.
    private fun rows(root: View, hosts: List<WidgetHost> = listOf(devbox, nas)): List<View> {
        val wide = root.findViewById<TextView>(R.id.widget_title).visibility == View.VISIBLE
        return hosts.map { HostWidgetViews.row(context, it, wide).apply(context, FrameLayout(context)).findViewById<View>(R.id.widget_row) }
    }

    private fun View.texts(): List<String> = when (this) {
        is TextView -> listOf(text.toString()).filter { it.isNotEmpty() && visibility == View.VISIBLE }
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).texts() }
        else -> emptyList()
    }

    @Test
    fun `the 4x2 face shows each host's name and address, and Connected on the connected one`() {
        val root = inflate(WidgetLayout.Wide, WidgetContent.Hosts(listOf(devbox, nas)))

        assertThat(root.findViewById<TextView>(R.id.widget_title).visibility).isEqualTo(View.VISIBLE)
        assertThat(rows(root).map { it.texts() })
            .containsExactly(listOf("devbox", "ada@devbox", "Connected"), listOf("nas", "admin@nas"))
            .inOrder()
    }

    @Test
    fun `the 2x2 face shows names only, leaves the title out and says the state to a screen reader`() {
        val root = inflate(WidgetLayout.Narrow, WidgetContent.Hosts(listOf(devbox, nas)))

        assertThat(root.findViewById<TextView>(R.id.widget_title).visibility).isEqualTo(View.INVISIBLE)
        val rows = rows(root)
        assertThat(rows.map { it.texts() }).containsExactly(listOf("devbox"), listOf("nas")).inOrder()
        assertThat(rows.map { it.contentDescription.toString() })
            .containsExactly("devbox, connected", "nas, not connected")
            .inOrder()
    }

    @Test
    fun `each list face is a layout of its own with one list, so a launcher never reuses one face's list for the other`() {
        val wide = inflate(WidgetLayout.Wide, WidgetContent.Hosts(listOf(devbox)))
        val narrow = inflate(WidgetLayout.Narrow, WidgetContent.Hosts(listOf(devbox)))

        assertThat(wide.findViewById<View>(R.id.widget_list_wide)).isNotNull()
        assertThat(wide.findViewById<View>(R.id.widget_list_narrow)).isNull()
        assertThat(narrow.findViewById<View>(R.id.widget_list_narrow)).isNotNull()
        assertThat(narrow.findViewById<View>(R.id.widget_list_wide)).isNull()
        assertThat(HostWidgetViews.build(context, 1, WidgetLayout.Wide, WidgetContent.Hosts(emptyList())).layoutId)
            .isNotEqualTo(HostWidgetViews.build(context, 1, WidgetLayout.Narrow, WidgetContent.Hosts(emptyList())).layoutId)
    }

    @Test
    fun `a row is pressed on a view inside the list item, not on the item itself`() {
        val items = listOf(true, false).flatMap { wide ->
            listOf(devbox, nas).map { HostWidgetViews.row(context, it, wide).apply(context, FrameLayout(context)) }
        }

        items.forEach { item ->
            assertThat(item.id).isNotEqualTo(R.id.widget_row)
            assertThat(item.findViewById<View>(R.id.widget_row)).isNotNull()
        }
    }

    @Test
    fun `a connected row is drawn with the stronger fill`() {
        val root = inflate(WidgetLayout.Wide, WidgetContent.Hosts(listOf(devbox, nas)))

        val (connected, other) = rows(root)
        assertThat(context.getColor(R.color.widget_row_connected)).isNotEqualTo(context.getColor(R.color.widget_row))
        assertThat(fill(connected)).isEqualTo(context.getColor(R.color.widget_row_connected))
        assertThat(fill(other)).isEqualTo(context.getColor(R.color.widget_row))
    }

    @Test
    fun `every row is at least 48dp tall`() {
        val root = inflate(WidgetLayout.Narrow, WidgetContent.Hosts(listOf(devbox, nas)))

        val min = 48 * context.resources.displayMetrics.density
        rows(root).forEach { assertThat(it.minimumHeight.toFloat()).isAtLeast(min) }
    }

    @Test
    fun `the 2x1 face counts the connected hosts and draws one dot per host`() {
        val root = inflate(WidgetLayout.Count, WidgetContent.Hosts(listOf(devbox, nas)))

        assertThat(root.findViewById<TextView>(R.id.widget_count_number).text.toString()).isEqualTo("1")
        assertThat(root.findViewById<ViewGroup>(R.id.widget_count_dots).childCount).isEqualTo(2)
        assertThat(root.contentDescription.toString()).isEqualTo("1 of 2 hosts connected")
    }

    @Test
    fun `the 2x1 face puts the connected dots first, so dots cut off for room are hosts not connected`() {
        val root = inflate(WidgetLayout.Count, WidgetContent.Hosts(listOf(nas, devbox, nas.copy(id = "id-nas2"))))

        val dots = root.findViewById<ViewGroup>(R.id.widget_count_dots)
        val filled = (0 until dots.childCount).map { ((dots.getChildAt(it) as ImageView).drawable as GradientDrawable).color != null }
        assertThat(filled).containsExactly(true, false, false).inOrder()
    }

    @Test
    fun `no hosts and an unreadable host file say different things`() {
        val empty = inflate(WidgetLayout.Wide, WidgetContent.Hosts(emptyList()))
        val unreadable = inflate(WidgetLayout.Wide, WidgetContent.Unreadable)

        assertThat(empty.findViewById<TextView>(R.id.widget_empty).text.toString())
            .isEqualTo(context.getString(R.string.widget_no_hosts))
        assertThat(unreadable.findViewById<TextView>(R.id.widget_empty).text.toString())
            .isEqualTo(context.getString(R.string.widget_unreadable))
        assertThat(inflate(WidgetLayout.Count, WidgetContent.Hosts(emptyList())).texts())
            .containsExactly(context.getString(R.string.widget_no_hosts_short))
        assertThat(inflate(WidgetLayout.Count, WidgetContent.Unreadable).texts())
            .containsExactly(context.getString(R.string.widget_unreadable_short))
    }

    private fun fill(row: View): Int? = (((row.background as RippleDrawable).getDrawable(0)) as GradientDrawable).color?.defaultColor
}
