"""The impairment path must not pass by silently falling back to direct UDP."""
import socket
import unittest

from media_path import BACKEND, LOCAL, MediaPath, media_path


class ImpairmentTest(unittest.TestCase):
    def test_round_trip_preserves_sender_and_does_not_mix_readers(self):
        with media_path('delay') as link, socket.socket(type=socket.SOCK_DGRAM) as backend:
            backend.bind((BACKEND, link.port))
            backend.settimeout(3)
            with socket.socket(type=socket.SOCK_DGRAM) as a, socket.socket(type=socket.SOCK_DGRAM) as b:
                for index, peer in enumerate((a, b)):
                    peer.settimeout(3)
                    peer.connect((LOCAL, link.port))
                    peer.send(bytes([index]))
                peers = {}
                for _ in range(2):
                    request, origin = backend.recvfrom(16)
                    self.assertEqual(origin[0], LOCAL)
                    peers[request] = origin
                    backend.sendto(request * 2, origin)
                self.assertEqual(len(set(peers.values())), 2)
                for index, peer in enumerate((a, b)):
                    self.assertEqual(peer.recv(16), bytes([index]) * 2)
                a.send(b'0')
                msg, addr = backend.recvfrom(16)
                self.assertEqual(msg, b'0')
                self.assertEqual(peers[bytes([0])], addr)
            self.assertRaises(AssertionError, link.verify)
        self.assertTrue(all(p.fileno() == -1 for p in link.peers.values()))

    def test_bound_delay_and_separate_media_loss_budgets(self):
        link = MediaPath('loss')
        for direction in link.counters:
            for _ in range(123):
                link.enqueue(direction, None, None, b'\x16' * 64, 0)  # DTLS-shaped control
            for _ in range(200):
                link.enqueue(direction, None, None, b'\x80' * 1024, 0)
            counts = link.counters[direction]
            self.assertEqual(counts, dict(datagrams=323, media=200, dropped=2, mediaBytes=198*1024))
        self.assertEqual(len(link.pending), 642)
        self.assertTrue(all(23_000_000 <= item[0] <= 47_000_000 for item in link.pending))
        self.assertRaises(AssertionError, link.verify)  # no active peers
        link.peers = {0: None, 1: None}
        self.assertEqual(link.verify()['profile'], 'loss')
        link.MAX_QUEUE = len(link.pending)
        self.assertRaises(BufferError, link.enqueue, 'toRelay', None, None, b'x', 0)

    def test_normal_fixture_has_no_socket_or_override(self):
        with media_path() as plain:
            self.assertIsNone(plain)
        self.assertRaises(KeyError, MediaPath, 'unrestricted')
