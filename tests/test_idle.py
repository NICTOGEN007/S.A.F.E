"""Models are unloaded after a quiet spell and never in the middle of a request."""

from __future__ import annotations

from server.idle import IdleUnloader


class Clock:
    def __init__(self):
        self.now = 0.0

    def __call__(self):
        return self.now


class Model:
    def __init__(self):
        self.unloads = 0

    def unload(self):
        self.unloads += 1


class AsyncModel(Model):
    async def unload(self):
        self.unloads += 1


async def test_unloads_after_the_idle_time_and_only_once():
    clock, stt, llm = Clock(), Model(), AsyncModel()
    idle = IdleUnloader([stt, llm, object()], idle_s=300, clock=clock)
    clock.now = 299
    assert not await idle.check()
    clock.now = 300
    assert await idle.check()
    assert (stt.unloads, llm.unloads) == (1, 1)
    clock.now = 900
    assert not await idle.check()  # already unloaded
    assert stt.unloads == 1


async def test_a_request_restarts_the_clock_and_allows_another_unload():
    clock, stt = Clock(), Model()
    idle = IdleUnloader([stt], idle_s=300, clock=clock)
    clock.now = 300
    assert await idle.check()
    clock.now = 400
    with idle.using():
        pass
    clock.now = 650
    assert not await idle.check()  # 250 s since that request
    clock.now = 700
    assert await idle.check()
    assert stt.unloads == 2


async def test_nothing_is_unloaded_while_a_request_runs():
    clock, stt = Clock(), Model()
    idle = IdleUnloader([stt], idle_s=300, clock=clock)
    with idle.using():
        clock.now = 10_000
        assert not await idle.check()
    assert stt.unloads == 0


async def test_zero_turns_it_off():
    clock, stt = Clock(), Model()
    idle = IdleUnloader([stt], idle_s=0, clock=clock)
    clock.now = 10_000
    assert not idle.enabled
    assert not await idle.check()


async def test_one_failing_model_does_not_stop_the_others():
    class Broken:
        def unload(self):
            raise RuntimeError("gone")

    clock, stt = Clock(), Model()
    idle = IdleUnloader([Broken(), stt], idle_s=1, clock=clock)
    clock.now = 5
    assert await idle.check()
    assert stt.unloads == 1
