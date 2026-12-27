package atom.ui.permission

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings

/**
 * The phone's shared storage (Download, Documents, DCIM...) without All files access: Android shows ATOM only the
 * files ATOM made there, so a list or search of those folders silently leaves out every other app's files. The file
 * and shell tools add [note] to what they return, so "the folder is empty" is never taken at face value.
 */
object SharedStorage {
    /** Paths that name shared storage, as tools and shell commands spell them. */
    private val SHARED = Regex("""(^|[\s'"=:(])(/sdcard|/storage/emulated|/storage/self)(/|\b)""")

    /** The same ask the personal search tools raise, so the user sees one prompt whichever tool needs it. */
    fun ask(context: Context) = PermissionAsk(
        "all_files", "All files access", "ATOM searches your photos, videos, music and documents only when you ask.",
        settings = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")),
    )

    /** Whether other apps' files in shared storage are hidden from ATOM. */
    fun hidden(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()

    /** Whether [text] (a path or a shell command) reaches into shared storage. */
    fun mentions(text: String): Boolean = SHARED.containsMatchIn(text)

    /** What to add to a result that came from shared storage, or "" when nothing is hidden. */
    fun note(context: Context, what: String): String =
        if (!hidden()) {
            ""
        } else {
            "\n(ATOM does not have All files access, so Android hides other apps' files in shared storage: this shows " +
                "only files ATOM made, and a folder can look empty when it is not. " +
                PermissionAsks.toolMessage(context, ask(context), what) + ")"
        }
}
