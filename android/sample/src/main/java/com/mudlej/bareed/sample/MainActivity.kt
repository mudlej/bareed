package com.mudlej.bareed.sample

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.concurrent.CountDownLatch

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<Button>(R.id.sample_crash_main).setOnClickListener {
            throw IllegalStateException("Crash on main thread")
        }
        findViewById<Button>(R.id.sample_crash_background).setOnClickListener {
            Thread({ throw IllegalStateException("Crash on a background thread") }, "sample-background").start()
        }
        findViewById<Button>(R.id.sample_crash_cause).setOnClickListener {
            val third = UnsupportedOperationException("Third cause")
            val second = IllegalStateException("Second cause", third)
            val first = IllegalArgumentException("First cause", second)
            throw RuntimeException("Top failure", first)
        }
        findViewById<Button>(R.id.sample_crash_oom).setOnClickListener {
            val kept = ArrayList<ByteArray>()
            while (true) {
                kept.add(ByteArray(1024 * 1024))
            }
        }
        findViewById<Button>(R.id.sample_crash_twice).setOnClickListener {
            val gate = CountDownLatch(1)
            val first = Thread({
                gate.await()
                throw IllegalStateException("Simultaneous crash one")
            }, "sample-crash-one")
            val second = Thread({
                gate.await()
                throw IllegalStateException("Simultaneous crash two")
            }, "sample-crash-two")
            first.start()
            second.start()
            gate.countDown()
        }
        findViewById<Button>(R.id.sample_open_second).setOnClickListener {
            startActivity(Intent(this, SecondActivity::class.java))
        }
        findViewById<Button>(R.id.sample_toggle_startup).setOnClickListener {
            val marker = File(filesDir, "crash-at-startup")
            if (marker.exists()) {
                marker.delete()
            } else {
                marker.createNewFile()
            }
            val enabled = marker.exists()
            Toast.makeText(
                this,
                getString(if (enabled) R.string.sample_startup_on else R.string.sample_startup_off),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
}
