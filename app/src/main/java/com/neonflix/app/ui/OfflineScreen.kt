package com.neonflix.app.ui

import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.neonflix.app.R

class OfflineScreen(root: View) {

    val root: View = root
    private val icon: ImageView = root.findViewById(R.id.offlineIcon)
    private val heading: TextView = root.findViewById(R.id.offlineHeading)
    private val message: TextView = root.findViewById(R.id.offlineMessage)
    private val retryButton: MaterialButton = root.findViewById(R.id.offlineRetryButton)

    init {
        icon.setImageResource(R.drawable.ic_cloud_off)
        heading.setText(R.string.no_internet_heading)
        message.setText(R.string.no_internet_message)
        retryButton.setText(R.string.retry)
    }

    fun setOnRetryClickListener(listener: (() -> Unit)?) {
        retryButton.setOnClickListener { listener?.invoke() }
    }
}
