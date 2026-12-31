package hev.htproxy

/**
 * Binding for hev-socks5-tunnel's JNI library. The CI workflow REGENERATES this file from the
 * library source it just built, so the method signatures always match that exact version.
 * This default matches the current upstream README.
 */
object TProxyService {
    init {
        System.loadLibrary("hev-socks5-tunnel")
    }

    external fun TProxyStartService(configPath: String, fd: Int): Boolean
    external fun TProxyStopService(): Boolean
    external fun TProxyIsRunning(): Boolean
    external fun TProxyGetStats(): LongArray
}
