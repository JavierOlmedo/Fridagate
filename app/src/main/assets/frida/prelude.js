// Runs before the selected scripts, see ScriptUtils.buildBundle().
//
// frida-inject exits as soon as the scripts are loaded, which is before most hooks run, so
// what they print afterwards would be lost. Copy it to logcat, where Fridagate reads it.
// send() is read-only, so the scripts get this one instead as a parameter.
globalThis.fridagateSend = send;

(function () {
  let write;
  try {
    write = new NativeFunction(
      Process.getModuleByName('liblog.so').getExportByName('__android_log_write'),
      'int', ['int', 'pointer', 'pointer']);
  } catch (e) {
    return; // no liblog in this process: the scripts still work, only their output is lost
  }
  const tag = Memory.allocUtf8String('FridagateJS');

  function toLogcat(priority, args) {
    const text = args.map(function (arg) {
      if (typeof arg === 'string') return arg;
      if (arg instanceof Error) return arg.stack || String(arg);
      try { return JSON.stringify(arg) || String(arg); } catch (e) { return String(arg); }
    }).join(' ');
    write(priority, tag, Memory.allocUtf8String(text));
  }

  function mirrored(original, priority) {
    return function (...args) {
      try { toLogcat(priority, args); } catch (e) { /* never break a script because of its log */ }
      return original.apply(this, args);
    };
  }

  console.log = mirrored(console.log, 4);     // ANDROID_LOG_INFO
  console.warn = mirrored(console.warn, 5);   // ANDROID_LOG_WARN
  console.error = mirrored(console.error, 6); // ANDROID_LOG_ERROR
  globalThis.fridagateSend = mirrored(send, 4);
})();

// Java.perform() waits for the app to load its classes, so an error in there also comes after
// frida-inject is gone. Without this the script would just stop, with no trace of why.
globalThis.fridagateReportErrors = function (java) {
  const perform = java.perform;
  java.perform = function (callback) {
    return perform.call(java, function () {
      try {
        return callback();
      } catch (e) {
        console.error(e);
        throw e;
      }
    });
  };
};
