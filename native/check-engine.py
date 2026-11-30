"""Offline stock provider probe. No URL, player fixture, cache, or external module."""
import json
import sys
import zipimport
from pathlib import Path


def offline(event, _args):
    if event in {"socket.connect", "socket.getaddrinfo", "socket.gethostbyname", "socket.sendto"}:
        raise RuntimeError(f"Unexpected network operation: {event}")


def main(archive, executable):
    sys.addaudithook(offline)
    sys.path.insert(0, str(archive.resolve()))
    import yt_dlp
    from yt_dlp.extractor.youtube import YoutubeIE
    from yt_dlp.extractor.youtube.jsc._builtin.ejs import ScriptSource, ScriptVariant
    from yt_dlp.extractor.youtube.jsc._director import initialize_jsc_director
    from yt_dlp.version import __version__

    if not isinstance(yt_dlp.__loader__, zipimport.zipimporter) or __version__ != "2026.11.23":
        raise ValueError("Did not import the pinned engine from the runtime ZIP")
    path = str(executable.resolve(strict=True))
    opts = yt_dlp.parse_options([
        "--ignore-config", "--no-plugin-dirs", "--no-cache-dir", "--no-remote-components",
        "--no-js-runtimes", "--js-runtimes", "quickjs:" + path, "--use-extractors", "youtube,generic",
    ])
    with yt_dlp.YoutubeDL(opts.ydl_opts, auto_init=False) as ydl:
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
