package dev.wadackel.limenty.data

import android.content.Context

/**
 * Says the credential preferences are in the current format, so a test that seeds an entry is not
 * taken for the previous version's passwords and deleted by the migration before it reads it.
 */
internal fun markCredentialFormatCurrent(context: Context) {
    context.getSharedPreferences("limenty-credentials-state", Context.MODE_PRIVATE)
        .edit().putInt("format", 2).commit()
}
