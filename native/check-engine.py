"""Offline stock transport and JS provider probe. No network, player fixture or cache."""
import io
import json
import os
import ssl
import sys
import zipimport
from pathlib import Path
from unittest.mock import patch


def offline(event, _args):
    if event in {"socket.connect", "socket.getaddrinfo", "socket.gethostbyname", "socket.sendto"}:
        raise RuntimeError(f"Unexpected network operation: {event}")


def check_transport(ydl, archive):
    import charset_normalizer
    import idna
    import requests
    import urllib3
    from yt_dlp.dependencies import certifi
    from yt_dlp.networking._requests import RequestsResponseAdapter

    packages = (requests, urllib3, charset_normalizer, idna)
    for module in packages:
        if (not isinstance(module.__loader__, zipimport.zipimporter)
                or module.__loader__.archive != str(archive)):
            raise ValueError(f"{module.__name__} did not load from the engine ZIP")
    if certifi is not None or requests.utils.DEFAULT_CA_BUNDLE_PATH != os.environ["SSL_CERT_FILE"]:
        raise ValueError("Expected the app-supplied CA bundle only")

    # Leave yt-dlp's preference, session and adapter code intact; stop just before I/O.
    pools = []

    def respond(pool, *args, **kwargs):
        pools.append(pool)
        return urllib3.HTTPResponse(body=io.BytesIO(b"ok"), status=200, preload_content=False)

    with patch.object(urllib3.HTTPSConnectionPool, "urlopen", respond):
        for path in ("first", "second"):
            with ydl.urlopen("https://example.invalid/" + path) as response:
                if not isinstance(response, RequestsResponseAdapter) or response.read() != b"ok":
                    raise ValueError("Stock yt-dlp did not select RequestsRH")
    if len(pools) != 2 or pools[0] is not pools[1]:
        raise ValueError("Same-origin requests did not reuse a connection pool")
    context = pools[0].conn_kw["ssl_context"]
    if not context.check_hostname or context.verify_mode != ssl.CERT_REQUIRED:
        raise ValueError("RequestsRH did not enable TLS verification")
    print("Stock RequestsRH reused an HTTPS pool with verification enabled: "
          + ", ".join(f"{m.__name__} {m.__version__}" for m in packages))


def main(archive, executable):
    sys.addaudithook(offline)
    archive = archive.resolve(strict=True)
    sys.path.insert(0, str(archive))
    os.environ.setdefault("SSL_CERT_FILE", str(archive.with_name("android-test-roots.pem")))
    import yt_dlp
    from yt_dlp.extractor.youtube import YoutubeIE
    from yt_dlp.extractor.youtube.jsc._builtin.ejs import ScriptSource, ScriptVariant
    from yt_dlp.extractor.youtube.jsc._director import initialize_jsc_director
    from yt_dlp.version import __version__

    if not isinstance(yt_dlp.__loader__, zipimport.zipimporter) or __version__ != "2026.11.23":
        raise ValueError("Did not import the pinned engine from the runtime ZIP")
    path = str(executable.resolve(strict=True))
    opts = yt_dlp.parse_options([
        "--ignore-config", "--no-plugin-dirs", "--no-cache-dir", "--no-remote-components", "--proxy", "",
        "--no-js-runtimes", "--js-runtimes", "quickjs:" + path, "--use-extractors", "youtube,generic",
    ])
    with yt_dlp.YoutubeDL(opts.ydl_opts, auto_init=False) as ydl:
        check_transport(ydl, archive)
        if ydl.params["remote_components"] or set(ydl.params["js_runtimes"]) != {"quickjs"}:
            raise ValueError("Expected only local QuickJS")
        provider = initialize_jsc_director(YoutubeIE(ydl)).providers["QuickJS"]
        info = provider.runtime_info
        if (not provider.is_available() or provider.is_dev or not info or info.name != "quickjs"
                or info.path != path or info.version != "2026-06-04"):
            raise ValueError(f"Stock provider did not recognize the pinned qjs: {info}")
        lib, core = provider._lib_script, provider._core_script
        for script in (lib, core):
            if (script.source is not ScriptSource.BUILTIN or script.variant is not ScriptVariant.UNMINIFIED
                    or script.version != "0.8.0"):
                raise ValueError(f"Unexpected resource: {script}")
        # Exercise the stock temporary-file/subprocess protocol, without
        # requesting or simulating a service challenge.
        code = lib.code + "\nObject.assign(globalThis, lib);\n" + core.code + """
            console.log(JSON.stringify([typeof jsc, astring.generate(meriyah.parse('1 + 2;')).trim()]));
        """
        if json.loads(provider._run_js_runtime(code)) != ["function", "1 + 2;"]:
            raise ValueError("Packaged EJS resources did not execute in QuickJS")
        print(f"Stock yt-dlp {__version__}: {info.name}-{info.version}; "
              "both EJS 0.8.0 resources verified and executed from zipimport (builtin, offline).")


if __name__ == "__main__":
    main(*map(Path, sys.argv[1:]))
