"""A bounded, loopback-only impairment link for the disposable MediaMTX fixture.

One peer socket per browser endpoint preserves ICE/DTLS demultiplexing. The
advertised address is 127.0.0.1 and the real server listens only on 127.0.0.2.
No interface settings, file contents, keys, SDP or external hosts are used.
"""
from contextlib import contextmanager
import heapq
import random
import selectors
import socket
import threading
import time

# Delay in each direction between an endpoint and the local relay, jitter,
# and the period of simulated loss for RTP/RTCP datagrams only.
PROFILES = {'delay': (18, 4, 0), 'loss': (35, 12, 100)}
LOCAL = '127.0.0.1'
BACKEND = '127.0.0.2'


class MediaPath:
    MAX_PEERS = 16
    MAX_QUEUE = 2048
    MAX_BYTES = 4 << 20

    def __init__(self, profile):
        self.profile = profile
        self.delay, self.jitter, self.period = PROFILES[profile]
        self.random = random.Random(81357)
        self.stop = threading.Event()
        self.error = None
        self.port = None
        self.peers = {}
        self.pending = []
        self.buffered = self.peak = self.serial = self.rejected = 0
        self.counters = {k: dict(datagrams=0, media=0, dropped=0, mediaBytes=0)
                         for k in ('toRelay', 'fromRelay')}

    def enqueue(self, direction, sock, destination, data, now):
        counter = self.counters[direction]
        counter['datagrams'] += 1
        if len(data) >= 8 and data[0] & 0xc0 == 0x80:
            # Recognize only the two version bits. Never parse the encrypted media.
            counter['media'] += 1
            if self.period and counter['media'] % self.period == 0:
                counter['dropped'] += 1
                return
            counter['mediaBytes'] += len(data)
        if len(self.pending) >= self.MAX_QUEUE or self.buffered + len(data) > self.MAX_BYTES:
            raise BufferError('Test media queue exceeded its bound')
        due = now + (self.delay + self.random.randint(-self.jitter, self.jitter)) * 1_000_000
        self.serial += 1
        self.buffered += len(data)
        self.peak = max(self.peak, self.buffered)
        heapq.heappush(self.pending, (due, self.serial, sock, destination, data))

    def run(self, link):
        try:
            with selectors.DefaultSelector() as selector:
                selector.register(link, selectors.EVENT_READ)
                while not self.stop.is_set():
                    now = time.monotonic_ns()
                    while self.pending and self.pending[0][0] <= now:
                        _, _, sock, address, data = heapq.heappop(self.pending)
                        self.buffered -= len(data)
                        if address is None:
                            sock.send(data)
                        else:
                            sock.sendto(data, address)
                    delay = min(.05, (self.pending[0][0] - now) / 1e9) if self.pending else .05
                    for key, _ in selector.select(delay):
                        try:
                            data, sender = key.fileobj.recvfrom(65535)
                        except (ConnectionResetError, ConnectionRefusedError):
                            # The peer can disappear between the last RTP packet and DELETE.
                            continue
                        if key.data is None:
                            if sender[0] != LOCAL:
                                self.rejected += 1
                                continue
                            if sender not in self.peers:
                                if len(self.peers) >= self.MAX_PEERS:
                                    raise BufferError('Unexpected number of test peers')
                                upstream = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
                                self.peers[sender] = upstream
                                upstream.bind((LOCAL, 0))
                                upstream.connect((BACKEND, self.port))
                                selector.register(upstream, selectors.EVENT_READ, sender)
                            self.enqueue('toRelay', self.peers[sender], None, data, time.monotonic_ns())
                        elif sender == (BACKEND, self.port):
                            self.enqueue('fromRelay', link, key.data, data, time.monotonic_ns())
                        else:
                            self.rejected += 1
        except Exception as exc:
            self.error = exc
        finally:
            for peer in self.peers.values():
                peer.close()

    def report(self):
        return dict(profile=self.profile, delayMs=self.delay, jitterMs=self.jitter,
                    dropEvery=self.period, peakBytes=self.peak, rejected=self.rejected,
                    peers=len(self.peers), **{k: v.copy() for k, v in self.counters.items()})

    def verify(self):
        if self.error:
            raise self.error
        result = self.report()
        if result['peers'] < 2 or result['rejected']:
            raise AssertionError('Expected only local test peers')
        for direction in ('toRelay', 'fromRelay'):
            counters = result[direction]
            if counters['media'] < 100 or counters['mediaBytes'] < 64*1024:
                raise AssertionError('Insufficient traffic through simulated link')
            if self.period and not counters['dropped']:
                raise AssertionError('No simulated loss observed')
        return result


@contextmanager
def media_path(profile=None):
    if not profile:
        yield None
        return
    path = MediaPath(profile)
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as public:
        public.bind((LOCAL, 0))
        path.port = public.getsockname()[1]
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as check:
            check.bind((BACKEND, path.port))
        worker = threading.Thread(target=path.run, args=(public,), name='StageLink-test-link', daemon=True)
        worker.start()
        try:
            yield path
        finally:
            path.stop.set()
            worker.join(timeout=2)
            if worker.is_alive():
                raise TimeoutError('Test media link did not exit')
            if path.error:
                raise path.error
