"""Single-transfer launcher for both standby and on-demand Discover workers."""
import json
import sys
import time

import yt_dlp.extractor.extractors
import yt_dlp.extractor.generic
import yt_dlp.extractor.youtube
from yt_dlp.networking.common import _REQUEST_HANDLERS
from yt_dlp.utils import Popen


def measure(kind, connection, operation, *args, resource=None, **kwargs):
    start = time.perf_counter_ns()
    try:
        return operation(*args, **kwargs)
    finally:
        elapsed = (time.perf_counter_ns() - start) // 1_000_000
        suffix = f':{resource}' if resource else ''
        print(f'AKULA_STEP:{kind}:{connection}:{elapsed}{suffix}', flush=True)


def request_kind(url):
    # Never send the path, query, host or response to Android.
    path = url.partition('?')[0]
    if path.endswith('/watch'):
        return 'WATCH_PAGE'
    if path.endswith('/youtubei/v1/player'):
        return 'PLAYER_API'
    if path.endswith('/youtubei/v1/next'):
        return 'WATCH_DETAILS'
    if path.endswith('/base.js') or ('/s/player/' in path and path.endswith('.js')):
        return 'PLAYER_SCRIPT'
    if '/manifest/' in path or path.endswith(('.m3u8', '.mpd')):
        return 'MANIFEST'
    if '/videoplayback' in path:
        return 'MEDIA'
    return 'OTHER_HTTP'


def observe_http():
    from urllib3.connectionpool import HTTPConnectionPool
    from yt_dlp.networking._requests import RequestsResponseAdapter

    # The pool discards stale sockets before this point. A connection object
    # without an open socket still has to connect, including for HTTPS.
    send = HTTPConnectionPool._make_request
    read = RequestsResponseAdapter._real_read

    def timed_request(pool, conn, method, url, *args, **kwargs):
        state = 'NEW' if conn.sock is None else 'REUSED'
        return measure(request_kind(url), state, send, pool, conn, method, url, *args, **kwargs)

    def timed_read(response, amt=None):
        if amt is not None:  # Do not instrument each chunk of a media download.
            return read(response, amt)
        return measure('HTTP_BODY', 'NONE', read, response, amt, resource=request_kind(response.url))

    HTTPConnectionPool._make_request = timed_request
    RequestsResponseAdapter._real_read = timed_read


def reaped_child_cpu():
    # Lifetime CPU for all children reaped by this worker, including concurrent ones.
    try:
        import resource
        usage = resource.getrusage(resource.RUSAGE_CHILDREN)
        return usage.ru_utime + usage.ru_stime
    except (ImportError, AttributeError, NotImplementedError, OSError, ValueError):
        return None


def observe_javascript():
    communicate = Popen.communicate_or_kill

    def timed_communicate(process, *args, **kwargs):
        if '--script' not in process.args:
            return communicate(process, *args, **kwargs)
        cpu_start = reaped_child_cpu()
        start = time.perf_counter_ns()
        try:
            return communicate(process, *args, **kwargs)
        finally:
            elapsed = (time.perf_counter_ns() - start) // 1_000_000
            cpu_end = reaped_child_cpu()
            print(f'AKULA_STEP:JAVASCRIPT:NONE:{elapsed}', flush=True)
            if cpu_start is None or cpu_end is None or cpu_end < cpu_start:
                print('AKULA_JS_CPU:UNAVAILABLE', flush=True)
            else:
                cpu_ms = round((cpu_end - cpu_start) * 1000)
                print(f'AKULA_STEP:JAVASCRIPT_CPU:NONE:{cpu_ms}', flush=True)

    Popen.communicate_or_kill = timed_communicate


if __name__ == '__main__':
    arguments = sys.argv[1:]
    if not arguments:
        request = sys.stdin.buffer.read()
        if not request:
            sys.exit(0)
        arguments = json.loads(request)
    if 'Requests' in _REQUEST_HANDLERS:
        observe_http()
        print('AKULA_POOL:READY', flush=True)
    else:
        print('AKULA_POOL:UNAVAILABLE', flush=True)
    observe_javascript()
    yt_dlp.main(arguments)
