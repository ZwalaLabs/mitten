package com.askmitten.app

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText

// Debug only. scripts/ask.sh writes the task to files/debug-task.txt and starts this, which fills the sheet with it and sends
// it from the sheet's own field, only once that field has focus and holds exactly the task. With --ez open true it types the
// task into the sheet as it stands, which a task about shared text needs.
class DebugTask : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The script's id for this start, so it reads only this start's outcome.
        val id = intent.getStringExtra("id").orEmpty()
        val file = java.io.File(filesDir, "debug-task.txt")
        val task = file.takeIf { it.exists() }?.readText()
        file.delete()
        if (task.isNullOrBlank()) {
            Log.i(TAG, "debug task $id: no task file; not sent")
            return finish()
        }
        val open = intent.getBooleanExtra("open", false)
        val app = application
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                if (a !is AskActivity) return
                app.unregisterActivityLifecycleCallbacks(this)
                a.window.decorView.post {
                    if (open) field(a.window.decorView)?.run {
                        requestFocus()
                        setText(task)
                    }
                    val field = a.currentFocus as? EditText
                    if (field?.text?.toString() == task) {
                        Log.i(TAG, "debug task $id sent")
                        field.onEditorAction(EditorInfo.IME_ACTION_SEND)
                    } else Log.i(TAG, "debug task $id: the sheet's field doesn't hold the task; not sent")
                }
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        startActivity((if (open) AskActivity.look(this) else AskActivity.open(this, AskActivity.OPEN_FILL, task)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private fun field(v: View): EditText? = v as? EditText ?: (v as? ViewGroup)?.run { (0 until childCount).firstNotNullOfOrNull { field(getChildAt(it)) } }

    private companion object {
        const val TAG = "mitten"
    }
}
