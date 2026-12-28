package dev.apksim.art;

import java.io.*;
import java.net.*;
import java.security.Principal;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.*;
import javax.net.ssl.*;

/** The recorded peer of a socket-backed HTTP/1 client. Only ever layered over an in-memory
 * ReplayWire. An unconnected JDK socket supplies the configurable protocol and suite lists. */
final class ReplayTls extends SSLSocket {
  private final GuestSocket raw;
  private final SSLSocket config;
  private final boolean autoClose;
  private final Vm vm;
  private final String host;
  private final int port;
  private final List<HandshakeCompletedListener> listeners = new ArrayList<>();
  private SSLSession session;

  ReplayTls(Vm vm, GuestSocket raw, String host, int port, boolean autoClose) throws IOException {
    this.vm = vm;
    this.raw = raw;
    this.host = host;
    this.port = port;
    this.autoClose = autoClose;
    raw.wire.secure();
    config = (SSLSocket) SSLSocketFactory.getDefault().createSocket();
  }

  @Override public synchronized void startHandshake() throws IOException {
    if (session != null) return;
    if (raw.isClosed() || !Connectivity.online(vm)) throw new SocketException("network unavailable");
    if (getEnabledCipherSuites().length == 0 || getEnabledProtocols().length == 0)
      throw new SSLHandshakeException("no enabled TLS suite or protocol");
    Certificate[] chain = vm.replay.certificates(host);
    session = new Recorded(chain, getEnabledCipherSuites()[0], getEnabledProtocols()[0]);
    HandshakeCompletedEvent event = new HandshakeCompletedEvent(this, session);
    for (HandshakeCompletedListener l : List.copyOf(listeners)) l.handshakeCompleted(event);
  }
  @Override public SSLSession getSession() {
    try { startHandshake(); return session; }
    catch (IOException e) { throw new IllegalStateException("no recorded TLS session", e); }
  }
  @Override public void addHandshakeCompletedListener(HandshakeCompletedListener l) { listeners.add(Objects.requireNonNull(l)); }
  @Override public void removeHandshakeCompletedListener(HandshakeCompletedListener l) {
    if (!listeners.remove(l)) throw new IllegalArgumentException("no such listener");
  }
  @Override public String[] getEnabledCipherSuites() { return config.getEnabledCipherSuites(); }
  @Override public void setEnabledCipherSuites(String[] names) { config.setEnabledCipherSuites(names); }
  @Override public String[] getSupportedCipherSuites() { return config.getSupportedCipherSuites(); }
  @Override public String[] getEnabledProtocols() { return config.getEnabledProtocols(); }
  @Override public void setEnabledProtocols(String[] protocols) { config.setEnabledProtocols(protocols); }
  @Override public String[] getSupportedProtocols() { return config.getSupportedProtocols(); }
  @Override public void setUseClientMode(boolean client) { config.setUseClientMode(client); }
  @Override public boolean getUseClientMode() { return config.getUseClientMode(); }
  @Override public void setNeedClientAuth(boolean need) { config.setNeedClientAuth(need); }
  @Override public boolean getNeedClientAuth() { return config.getNeedClientAuth(); }
  @Override public void setWantClientAuth(boolean want) { config.setWantClientAuth(want); }
  @Override public boolean getWantClientAuth() { return config.getWantClientAuth(); }
  @Override public void setEnableSessionCreation(boolean enabled) { config.setEnableSessionCreation(enabled); }
  @Override public boolean getEnableSessionCreation() { return config.getEnableSessionCreation(); }
  @Override public SSLParameters getSSLParameters() { return config.getSSLParameters(); }
  @Override public void setSSLParameters(SSLParameters p) { config.setSSLParameters(p); }
  @Override public String getApplicationProtocol() { return session == null ? null : ""; }
  @Override public InputStream getInputStream() throws IOException { startHandshake(); return raw.getInputStream(); }
  @Override public OutputStream getOutputStream() throws IOException { startHandshake(); return raw.getOutputStream(); }
  @Override public void connect(SocketAddress to, int timeout) throws IOException { throw new SocketException("already connected"); }
  @Override public void connect(SocketAddress to) throws IOException { connect(to, 0); }
  @Override public boolean isConnected() { return raw.isConnected(); }
  @Override public boolean isClosed() { return config.isClosed() || raw.isClosed(); }
  @Override public InetAddress getInetAddress() { return raw.getInetAddress(); }
  @Override public int getPort() { return port; }
  @Override public SocketAddress getRemoteSocketAddress() { return raw.getRemoteSocketAddress(); }
  @Override public void close() throws IOException {
    try { config.close(); } finally { if (autoClose) raw.close(); }
  }

  private final class Recorded implements SSLSession {
    private final Certificate[] chain;
    private final String suite, protocol;
    private final long at = System.currentTimeMillis();
    private final Map<String,Object> values = new HashMap<>();
    private boolean valid = true;
    Recorded(Certificate[] chain, String suite, String protocol) {
      this.chain = chain;
      this.suite = suite;
      this.protocol = protocol;
    }
    public String getCipherSuite() { return suite; }
    public String getProtocol() { return protocol; }
    public String getPeerHost() { return host; }
    public int getPeerPort() { return port; }
    public Certificate[] getPeerCertificates() { return chain.clone(); }
    public Certificate[] getLocalCertificates() { return null; }
    public Principal getPeerPrincipal() { return ((X509Certificate) chain[0]).getSubjectX500Principal(); }
    public Principal getLocalPrincipal() { return null; }
    public byte[] getId() { return new byte[0]; }
    public SSLSessionContext getSessionContext() { return null; }
    public long getCreationTime() { return at; }
    public long getLastAccessedTime() { return at; }
    public void invalidate() { valid = false; }
    public boolean isValid() { return valid && !isClosed(); }
    public int getPacketBufferSize() { return 18432; }
    public int getApplicationBufferSize() { return 16384; }
    public Object getValue(String key) { return values.get(key); }
    public String[] getValueNames() { return values.keySet().toArray(String[]::new); }
    public void putValue(String key, Object value) { values.put(key, value); }
    public void removeValue(String key) { values.remove(key); }
  }
}
