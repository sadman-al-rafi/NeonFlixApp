package com.neonflix.app.ui

import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.neonflix.app.R

class ConnectionErrorScreen(root: View) {

    val root: View = root
    private val icon: ImageView = root.findViewById(R.id.connectionErrorIcon)
    private val heading: TextView = root.findViewById(R.id.connectionErrorHeading)
    private val message: TextView = root.findViewById(R.id.connectionErrorMessage)
    private val retryButton: MaterialButton = root.findViewById(R.id.connectionErrorRetryButton)

    init {
        showUnableToConnect()
    }

    fun showUnableToConnect() {
        icon.setImageResource(R.drawable.ic_cloud_off)
        heading.setText(R.string.unable_to_connect_heading)
        message.setText(R.string.unable_to_connect_message)
        retryButton.setText(R.string.retry)
    }

    fun showProxyFailure() {
        icon.setImageResource(R.drawable.ic_cloud_off)
        heading.setText(R.string.proxy_unavailable_heading)
        message.setText(R.string.proxy_unavailable_message)
        retryButton.setText(R.string.retry)
    }

    fun setOnRetryClickListener(listener: (() -> Unit)?) {
        retryButton.setOnClickListener { listener?.invoke() }
    }
}
