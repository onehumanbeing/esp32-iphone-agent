// The oss build (GitHub / sideload) has no Google Play services: no attestor, so Manina AI Free keeps the
// Playground path (manina.ai sign-in). The play build's twin is src/play/.../Attestors.kt.
package ai.manina.agent.trial

import android.content.Context

object Attestors {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context): Attestor? = null
}
