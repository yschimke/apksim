#!/usr/bin/env python3
"""A node that leaves in the middle of a file: scripts/wearable-pilot-check.sh, section 9.

Usage: wearable-leaving-node.py SOCKET
Listens as phone-1, takes a channel and reads no more, so the file sent on it waits in the other's queue, and goes after
a second. PairedTest#peerLeavesBeforeTheFileIsSent has the other side.
"""
import base64, socket, sys, time

with socket.socket(socket.AF_UNIX) as server:
    server.bind(sys.argv[1])
    server.listen()
    server.settimeout(90)
    peer, _ = server.accept()
    server.close()  # the node does not come back
    with peer:
        peer.settimeout(60)
        peer.sendall(b"HELLO phone-1 " + base64.b64encode(b"Phone") + b"\n")
        said = b""
        while b" OPEN " not in said:
            got = peer.recv(256)
            if not got:
                sys.exit("the other node left first")
            said += got
        time.sleep(1)
