"""One request in a disposable media container, with faults only in this process."""

import errno
import sys
from unittest.mock import patch

sys.path.insert(0, "/opt")
import worker

owner, deadline = worker.read_request()
before_rename = sys.argv[1] == "before"
if before_rename:
    # Leave the actual checked part in place as on a failed rename.
    with patch.object(worker.Path, "rename", side_effect=OSError(errno.EIO, "rename failed")):
        outcome = worker.outcome(deadline)
    assert outcome == {"errorCode": "WORKER_UNAVAILABLE"} and worker.PART.is_file()
else:
    outcome = worker.outcome(deadline)
    assert "durationMs" in outcome and worker.PLAYBACK.is_file()

write_json = worker.json.dump
replies = []


def full_disk(reply, file):
    replies.append(reply)
    if len(replies) == 1:
        assert reply == owner | outcome
    else:
        assert reply == owner | {"errorCode": "NO_SPACE"}
        assert worker.NO_SPACE.is_file() and not worker.PLAYBACK.exists() and not worker.PART.exists()
    if before_rename and len(replies) == 2:
        # Removing the partial file released enough room for the error reply.
        return write_json(reply, file)
    raise OSError(errno.ENOSPC, "full")


def retry_or_interrupt(seconds):
    # In the second case even the error does not fit. Simulate a restart and
    # leave the request and marker for the regular container after the lease.
    if not before_rename and len(replies) == 2:
        raise InterruptedError


with patch.object(worker.json, "dump", full_disk), patch.object(worker.time, "sleep", retry_or_interrupt):
    try:
        worker.publish(owner, outcome, deadline, lambda _: None)
    except InterruptedError:
        assert not before_rename
assert len(replies) == 2
