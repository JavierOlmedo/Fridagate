/*
 * SSL pinning bypass for Fridagate.
 *
 * Makes the app accept the proxy's certificate even if it pins another one or doesn't trust
 * the proxy's CA. Works with Frida 16 and 17 and needs no certificate file on the device.
 *
 * Covers the platform TrustManager (HttpsURLConnection, WebView, most HTTP clients), Network
 * Security Config pins, custom TrustManagers, OkHttp 2/3/4/5 and TrustKit.
 * Not covered: native TLS stacks (Flutter, Cronet) and OkHttp with obfuscated class names.
 * For those, the log says which class rejected the certificate.
 */
Java.perform(function () {
  const TAG = '[ssl] ';

  // ART resets the methods of a class when it initializes it. The app has just been spawned, so
  // most of its classes aren't initialized yet and the hook would be lost without this.
  const Class = Java.use('java.lang.Class');
  const forName = Class.forName.overload('java.lang.String', 'boolean', 'java.lang.ClassLoader');
  function initialize(className, clazz) {
    forName.call(Class, className, true, clazz.class.getClassLoader());
  }

  // Replaces every overload of a method. Classes the app doesn't have are skipped in silence.
  function hook(className, methodName, implementation) {
    let clazz;
    try {
      clazz = Java.use(className);
      initialize(className, clazz);
    } catch (e) {
      return;
    }
    try {
      const method = clazz[methodName];
      if (method === undefined) return;
      method.overloads.forEach(function (overload) {
        overload.implementation = function (...args) {
          return implementation.call(this, overload, args);
        };
      });
      console.log(TAG + 'hooked ' + className + '.' + methodName);
    } catch (e) {
      console.error(TAG + className + '.' + methodName + ': ' + e.message);
    }
  }

  const ArrayList = Java.use('java.util.ArrayList');
  const Arrays = Java.use('java.util.Arrays');
  const asList = function (certificates) { return ArrayList.$new(Arrays.asList(certificates)); };

  // ── Platform TrustManager (Android 7+) ─────────────────────────────────────
  // Every chain check ends here. Returning the server's own chain means "trusted".
  hook('com.android.org.conscrypt.TrustManagerImpl', 'checkTrustedRecursive', function (overload, args) {
    return asList(args[0]);
  });
  hook('android.net.http.X509TrustManagerExtensions', 'checkServerTrusted', function (overload, args) {
    return asList(args[0]);
  });

  // ── <pin-set> in the Network Security Config ───────────────────────────────
  hook('android.security.net.config.NetworkSecurityTrustManager', 'checkPins', function () {});

  // ── Custom TrustManagers ───────────────────────────────────────────────────
  // Swap them for the platform's, already hooked above.
  try {
    const SSLContext = Java.use('javax.net.ssl.SSLContext');
    const TrustManagerFactory = Java.use('javax.net.ssl.TrustManagerFactory');
    const KeyStore = Java.use('java.security.KeyStore');
    const init = SSLContext.init.overload(
      '[Ljavax.net.ssl.KeyManager;', '[Ljavax.net.ssl.TrustManager;', 'java.security.SecureRandom');
    init.implementation = function (keyManagers, trustManagers, random) {
      let platform = trustManagers;
      try {
        const factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init.overload('java.security.KeyStore').call(factory, Java.cast(ptr(0), KeyStore));
        platform = factory.getTrustManagers();
      } catch (e) {
        console.error(TAG + 'could not get the platform TrustManager: ' + e.message);
      }
      init.call(this, keyManagers, platform, random);
    };
    console.log(TAG + 'hooked javax.net.ssl.SSLContext.init');
  } catch (e) {
    console.error(TAG + 'SSLContext.init: ' + e.message);
  }

  // ── OkHttp ─────────────────────────────────────────────────────────────────
  hook('okhttp3.CertificatePinner', 'check', function () {});
  hook('okhttp3.CertificatePinner', 'check$okhttp', function () {});
  hook('com.squareup.okhttp.CertificatePinner', 'check', function () {});

  // ── TrustKit ───────────────────────────────────────────────────────────────
  hook('com.datatheorem.android.trustkit.pinning.PinningTrustManager', 'checkServerTrusted', function () {});
  hook('com.datatheorem.android.trustkit.pinning.OkHostnameVerifier', 'verify', function () { return true; });

  // ── WebView errors ─────────────────────────────────────────────────────────
  hook('android.webkit.WebViewClient', 'onReceivedSslError', function (overload, args) {
    args[1].proceed();
  });

  // ── What is still rejected ─────────────────────────────────────────────────
  try {
    const Exception = Java.use('javax.net.ssl.SSLPeerUnverifiedException');
    const Throwable = Java.use('java.lang.Throwable');
    const create = Exception.$init.overload('java.lang.String');
    create.implementation = function (message) {
      create.call(this, message);
      const frame = Java.cast(this, Throwable).getStackTrace()[0];
      if (frame) {
        console.warn(TAG + 'certificate rejected by ' + frame.getClassName() + '.' + frame.getMethodName() +
          ', this class needs its own hook');
      }
    };
  } catch (e) {
    console.error(TAG + 'SSLPeerUnverifiedException: ' + e.message);
  }

  console.log(TAG + 'ready');
});
