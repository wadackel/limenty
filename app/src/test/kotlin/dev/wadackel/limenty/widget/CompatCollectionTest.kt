package dev.wadackel.limenty.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.widget.RemoteViewsCompatService
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.R
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * The rows each face is served up to Android 12, where the compat library hands the launcher a
 * list's rows through its own service, kept by widget and view id rather than by face.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class CompatCollectionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val realSdk = Build.VERSION.SDK_INT
    private val hosts = WidgetContent.Hosts(
        listOf(
            WidgetHost("id-devbox", "devbox", "ada@devbox", connected = true),
            WidgetHost("id-nas", "nas", "admin@nas", connected = false),
        ),
    )

    @After
    fun restoreSdk() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", realSdk)
    }

    private fun rowLayouts(widgetId: Int, listId: Int): List<String> {
        val service = Robolectric.buildService(RemoteViewsCompatService::class.java).create().get()
        val intent = Intent(context, RemoteViewsCompatService::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            .putExtra("androidx.core.widget.extra.view_id", listId)
        val factory = service.onGetViewFactory(intent).apply { onCreate() }
        return (0 until factory.count).map { context.resources.getResourceEntryName(factory.getViewAt(it).layoutId) }
    }

    @Test
    fun `on Android 12 the 2x2 face is served its own rows, not the 4x2 face's`() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 31)
        val info = AppWidgetProviderInfo().apply { provider = ComponentName(context, HostWidgetProvider::class.java) }
        shadowOf(AppWidgetManager.getInstance(context)).putWidgetInfo(5, info)

        SystemWidgets(context).show(5, hosts)

        assertThat(rowLayouts(5, R.id.widget_list_narrow))
            .containsExactly("widget_row_narrow_connected", "widget_row_narrow").inOrder()
        assertThat(rowLayouts(5, R.id.widget_list_wide))
            .containsExactly("widget_row_wide_connected", "widget_row_wide").inOrder()
    }
}
