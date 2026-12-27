import ImageIO
import CoreVideo
import XCTest
@testable import IPhoneAgent

/// `video` chunk reassembly (docs/ble-protocol.md).
final class VideoTests: XCTestCase {
    typealias F = VideoAssembler.Flags

    func chunk(_ seq: UInt16, _ flags: F, _ payload: [UInt8], ms: UInt32? = nil) -> Data {
        var d = Data([UInt8(seq & 0xff), UInt8(seq >> 8), flags.rawValue])
        if let ms { d.append(contentsOf: [UInt8(ms & 0xff), UInt8(ms >> 8 & 0xff), UInt8(ms >> 16 & 0xff), UInt8(ms >> 24)]) }
        d.append(contentsOf: payload)
        return d
    }

    let sps: [UInt8] = [0, 0, 0, 1, 0x67, 1, 2]
    let idr: [UInt8] = [0, 0, 0, 1, 0x65, 9, 9]
    let p: [UInt8] = [0, 0, 0, 1, 0x41, 7]

    func testInOrderChunksMakeAccessUnits() {
        var a = VideoAssembler()
        XCTAssertEqual(a.add(chunk(0, [.start, .end, .config], sps, ms: 1000))?.config, true)
        XCTAssertNil(a.add(chunk(1, [.start, .idr], Array(idr[0..<5]), ms: 1001)))
        let unit = a.add(chunk(2, [.end, .idr], Array(idr[5...])))
        XCTAssertEqual(unit, AccessUnit(data: Data(idr), idr: true, config: false, snap: false, boardMs: 1001))
        XCTAssertEqual(a.add(chunk(3, [.start, .end], p, ms: 1200))?.data, Data(p))
        XCTAssertEqual(a.drops, 0)
    }

    func testGapDropsUntilTheNextKeyUnit() {
        var a = VideoAssembler()
        _ = a.add(chunk(10, [.start, .end, .idr], idr, ms: 1))
        XCTAssertNil(a.add(chunk(11, [.start], p, ms: 2)))
        XCTAssertNil(a.add(chunk(13, [.end], p)))           // 12 lost: the half unit is dropped
        XCTAssertEqual(a.drops, 1)
        XCTAssertNil(a.add(chunk(14, [.start, .end], p, ms: 3)))  // a P-frame after a gap is useless
        XCTAssertNotNil(a.add(chunk(15, [.start, .end, .config], sps, ms: 4)))  // recovered on CONFIG
        XCTAssertNotNil(a.add(chunk(16, [.start, .end], p, ms: 5)))
    }

    func testALateChunkFromTheOtherLinkIsStaleNotAGap() {
        var a = VideoAssembler()
        _ = a.add(chunk(100, [.start, .end, .idr], idr, ms: 1))
        XCTAssertNotNil(a.add(chunk(101, [.start, .end], p, ms: 2)))
        XCTAssertNil(a.add(chunk(99, [.start, .end], p, ms: 0)))   // BLE, after newer Wi-Fi chunks
        XCTAssertNil(a.add(chunk(101, [.start, .end], p, ms: 2)))  // a duplicate
        XCTAssertEqual(a.drops, 0)
        XCTAssertNotNil(a.add(chunk(102, [.start, .end], p, ms: 3)))  // still in step
        XCTAssertNil(a.add(chunk(40000, [.start, .end], p, ms: 4)))  // far off: a real gap
        XCTAssertGreaterThan(a.drops, 0)
    }

    func testRecoversOnIDRAndWrapsSeq() {
        var a = VideoAssembler()
        _ = a.add(chunk(65534, [.start, .end, .idr], idr, ms: 1))
        XCTAssertNotNil(a.add(chunk(65535, [.start, .end], p, ms: 2)))
        XCTAssertNotNil(a.add(chunk(0, [.start, .end], p, ms: 3)))  // u16 wrap is not a gap
        XCTAssertEqual(a.drops, 0)
        XCTAssertNil(a.add(chunk(5, [.start, .end], p, ms: 4)))
        XCTAssertEqual(a.drops, 4)
        let unit = a.add(chunk(6, [.start, .end, .idr, .snap], idr, ms: 5))
        XCTAssertEqual(unit?.snap, true)
    }

    func testWaitsForAKeyUnitAtStartAndIgnoresBench() {
        var a = VideoAssembler()
        XCTAssertNil(a.add(chunk(0, [.start, .end], p, ms: 1)))
        XCTAssertNil(a.add(chunk(1, [.bench], [UInt8](repeating: 0, count: 100))))
        XCTAssertEqual(a.benchBytes, 103)
        XCTAssertNotNil(a.add(chunk(2, [.start, .end, .idr], idr, ms: 2)))
    }

    func testAnnexBSplitsNALUnits() {
        let units = annexBUnits(Data(sps + [0, 0, 1, 0x68, 5] + idr))
        XCTAssertEqual(units.map { $0.first! & 0x1f }, [7, 8, 5])
        XCTAssertEqual(units[0], Data([0x67, 1, 2]))
    }

    /// A GOP replay skips the frames no later frame is decoded from (nal_ref_idc 0); never an IDR or a reference P.
    /// A frozen GOP with the link still up and no video: ask the board to resume, at most every 10 s (case 36).
    func testAFrozenGOPWithNoVideoAsksTheBoardToResume() {
        XCTAssertTrue(VideoFeed.frozenResumeDue(frozen: true, resumeMs: 5, unitAge: 4, sinceAsked: 60))
        XCTAssertFalse(VideoFeed.frozenResumeDue(frozen: false, resumeMs: 5, unitAge: 4, sinceAsked: 60), "not frozen")
        XCTAssertFalse(VideoFeed.frozenResumeDue(frozen: true, resumeMs: nil, unitAge: 4, sinceAsked: 60), "no place to go on from")
        XCTAssertFalse(VideoFeed.frozenResumeDue(frozen: true, resumeMs: 5, unitAge: 1, sinceAsked: 60), "video still flows (from the tail)")
        XCTAssertFalse(VideoFeed.frozenResumeDue(frozen: true, resumeMs: 5, unitAge: 4, sinceAsked: 5), "asked just now")
    }

    /// A retry of the background renew after the decode path already replayed the GOP into a working session:
    /// skipped, not a second full replay (2026-11-27: 36 s + 38 s before a run's first frame).
    func testARenewRetryAfterAReplayThatWorkedIsSkipped() {
        XCTAssertTrue(H264Decoder.retryNeeded(attempt: 1, replaysAtFirstTry: 3, replays: 3), "the first try always runs")
        XCTAssertTrue(H264Decoder.retryNeeded(attempt: 2, replaysAtFirstTry: 3, replays: 3), "nothing worked since")
        XCTAssertFalse(H264Decoder.retryNeeded(attempt: 2, replaysAtFirstTry: 3, replays: 4), "the decode path replayed it")
    }

    /// A decode failure breaks the reference chain until any IDR; a packet the board lost, only until an IDR stamped
    /// after it (the GOP resent from the older IDR has the same hole). Frames are held back while it is broken.
    func testTheReferenceChainBreaksAndMendsOnlyOnAKeyframeFromAfterTheLoss() {
        var chain = RefChain()
        XCTAssertTrue(chain.whole)
        XCTAssertTrue(chain.breakOff("decode failed -12909"))
        XCTAssertFalse(chain.whole)
        XCTAssertFalse(chain.breakOff("decode callback status -12909"), "already broken: not a new break")
        XCTAssertEqual(chain.why, "decode failed -12909")
        XCTAssertTrue(chain.idr(at: 10), "any IDR mends a decode failure")
        XCTAssertTrue(chain.whole)
        XCTAssertFalse(chain.idr(at: 20), "whole: nothing to mend")

        XCTAssertTrue(chain.breakOff("the board lost 1 AirPlay video packet", after: 5_000, lastIDR: 1_000))
        XCTAssertFalse(chain.idr(at: 1_000), "the board's GOP from its older IDR still has the hole")
        XCTAssertFalse(chain.idr(at: 5_000))
        XCTAssertFalse(chain.breakOff("the board lost 2 AirPlay video packets", after: 7_000, lastIDR: 1_000))
        XCTAssertEqual(chain.after, 7_000, "a later loss needs an IDR after it too")
        XCTAssertFalse(chain.idr(at: 6_000))
        XCTAssertTrue(chain.idr(at: 7_500))
        XCTAssertTrue(chain.whole)
    }

    /// The loss may be from before an IDR decoded since the previous status: that IDR mended it, so no break (holding
    /// the picture until the next IDR would cost minutes on a still screen). No IDR yet, or an older one: a break.
    func testABoardLossBeforeTheNewestKeyframeIsNoBreak() {
        var chain = RefChain()
        XCTAssertFalse(chain.breakOff("lost", after: 5_000, lastIDR: 5_200))
        XCTAssertTrue(chain.whole)
        XCTAssertTrue(chain.breakOff("lost", after: 5_000, lastIDR: nil))
        var other = RefChain()
        XCTAssertTrue(other.breakOff("lost", after: nil, lastIDR: 9_000), "no time for the loss: break, any IDR mends")
        XCTAssertTrue(other.idr(at: 1))
    }

    /// The board's `lost` going up between statuses is a loss; the first status, a missing field or a board that
    /// restarted (counting from 0 again) is not.
    func testTheBoardsLostCountGoingUpIsALoss() {
        XCTAssertTrue(VideoFeed.boardLost(previous: 3, now: 4))
        XCTAssertFalse(VideoFeed.boardLost(previous: 4, now: 4))
        XCTAssertFalse(VideoFeed.boardLost(previous: nil, now: 4), "the first status")
        XCTAssertFalse(VideoFeed.boardLost(previous: 4, now: nil), "older firmware, or a status without it")
        XCTAssertFalse(VideoFeed.boardLost(previous: 9, now: 0), "the board restarted")
    }

    func testReplaySkipsOnlyUnreferencedSlices() {
        let start: [UInt8] = [0, 0, 0, 1]
        func unit(_ headers: [UInt8]) -> Data { Data(headers.flatMap { start + [$0, 0x88, 0x84] }) }
        XCTAssertTrue(H264Decoder.unreferenced(unit([0x01])))           // P slice, nal_ref_idc 0
        XCTAssertFalse(H264Decoder.unreferenced(unit([0x41])))          // P slice, referenced
        XCTAssertFalse(H264Decoder.unreferenced(unit([0x65])))          // IDR
        XCTAssertFalse(H264Decoder.unreferenced(unit([0x09, 0x06])))    // no slice at all
        XCTAssertFalse(H264Decoder.unreferenced(unit([0x01, 0x21])))    // one of two slices referenced
        XCTAssertTrue(H264Decoder.unreferenced(unit([0x09, 0x01, 0x01])))
    }
}


/// A snap acknowledgement cannot stand in for a newly decoded image.
@MainActor final class VideoFeedTests: XCTestCase {
    func testSnapRejectsAcknowledgementWithoutANewDecodedImage() async throws {
        let device = FrameDevice(), feed = VideoFeed()
        feed.device = device
        feed.show(Data([1]), width: 10, height: 20)
        do {
            _ = try await feed.snap(decodeWait: 0.02)
            XCTFail("An acknowledged snap with only the old frame must fail")
        } catch {
            XCTAssertTrue(error.localizedDescription.contains("no new screen image"))
        }
        XCTAssertEqual(feed.frame, Data([1]))
        XCTAssertTrue(feed.broken)
    }

    func testSnapWaitsForDecodedImageAfterAcknowledgement() async throws {
        let device = FrameDevice(), feed = VideoFeed()
        feed.device = device
        device.onSend = { _ in
            Task { @MainActor in
                try? await Task.sleep(for: .milliseconds(25))
                feed.show(Data([2]), width: 10, height: 20)
            }
        }
        _ = try await feed.snap(decodeWait: 0.5)
        XCTAssertEqual(feed.frame, Data([2]))
        XCTAssertFalse(feed.broken)
    }

    func testSnapWaitsForTheDecoderToWorkThroughTheGOP() async throws {
        let decoder = H264Decoder(), feed = VideoFeed(decoder: decoder)
        let device = FrameDevice()
        feed.device = device
        device.onSend = { _ in
            decoder.queue.async { Thread.sleep(forTimeInterval: 0.3) }  // a long GOP still decoding after the ack
            decoder.queue.async { DispatchQueue.main.async { feed.show(Data([3]), width: 10, height: 20) } }
        }
        _ = try await feed.snap(decodeWait: 0.05)
        XCTAssertEqual(feed.frame, Data([3]))
    }

    func testAReplayedOlderFrameIsNotShown() async throws {
        let decoder = H264Decoder(), feed = VideoFeed(decoder: decoder)
        func frame(_ b: UInt8, ms: UInt32, snap: Bool = false) -> H264Decoder.Frame {
            H264Decoder.Frame(jpeg: Data([b]), width: 10, height: 20, decodeMs: 1,
                              unit: AccessUnit(data: Data(repeating: 0, count: 500), idr: false, config: false, snap: snap, boardMs: ms))
        }
        for f in [frame(1, ms: 5000), frame(2, ms: 1000), frame(3, ms: 5000), frame(4, ms: 2000, snap: true), frame(5, ms: 6000)] {
            decoder.onFrame?(f)
            try await Task.sleep(for: .milliseconds(15))
            if f.jpeg == Data([2]) { XCTAssertEqual(feed.frame, Data([1])) }  // the replay from the IDR stays hidden
            if f.jpeg == Data([4]) { XCTAssertEqual(feed.frame, Data([4])) }  // a snap still shows
        }
        XCTAssertEqual(feed.frame, Data([5]))
        feed.resetStream()
        decoder.onFrame?(frame(6, ms: 100))  // a rebooted board starts its clock over
        try await Task.sleep(for: .milliseconds(15))
        XCTAssertEqual(feed.frame, Data([6]))
    }

    func testLateDecodedImageFromDisconnectedLinkCannotReplaceTheScreen() async throws {
        let decoder = H264Decoder(), feed = VideoFeed(decoder: decoder)
        feed.show(Data([1]), width: 10, height: 20)
        let previous = feed.updated
        feed.linkLost()
        let old = H264Decoder.Frame(jpeg: Data([9]), width: 10, height: 20, decodeMs: 1,
                                    unit: AccessUnit(data: Data(), idr: true, config: false, snap: false, boardMs: 0))
        decoder.onFrame?(old)
        try await Task.sleep(for: .milliseconds(25))
        XCTAssertEqual(feed.frame, Data([1]))
        XCTAssertEqual(feed.updated, previous)
        XCTAssertTrue(feed.broken)
        feed.show(Data([2]), width: 10, height: 20)
        XCTAssertEqual(feed.frame, Data([2]))
        XCTAssertFalse(feed.broken)
    }

    func testSnapRejectsNewImageWhenSubsequentVideoChunksWereLost() async {
        let device = FrameDevice(), feed = VideoFeed()
        feed.device = device
        device.onSend = { _ in
            feed.show(Data([2]), width: 10, height: 20)
            feed.receive(Data([0, 0, 0]))
            feed.receive(Data([2, 0, 0]))  // a sequence gap invalidates that image
        }
        do {
            _ = try await feed.snap(decodeWait: 0.02)
            XCTFail("A newer image followed by a video gap must not pass as a healthy snap")
        } catch {
            XCTAssertTrue(feed.broken)
        }
    }

    func testAResumedUnitIsTakenAfterAGapWithoutWaitingForAKeyframe() {
        func chunk(_ seq: UInt16, _ flags: VideoAssembler.Flags, ms: UInt32) -> Data {
            Data([UInt8(seq & 0xff), UInt8(seq >> 8), flags.rawValue, UInt8(ms & 0xff), UInt8(ms >> 8 & 0xff), 0, 0, 7])
        }
        var a = VideoAssembler()
        XCTAssertNotNil(a.add(chunk(1, [.start, .end, .idr], ms: 10)))
        XCTAssertNil(a.add(chunk(5, [.start, .end], ms: 30)))  // after a gap a plain unit waits for a keyframe
        let resumed = a.add(chunk(9, [.start, .end, .resume], ms: 20))
        XCTAssertEqual(resumed?.boardMs, 20)
        XCTAssertNotNil(a.add(chunk(10, [.start, .end], ms: 40)))
    }

    func testResumePointFollowsDecodedUnitsAndIsForgottenOnDecoderErrors() async throws {
        let decoder = H264Decoder(), feed = VideoFeed(decoder: decoder)
        XCTAssertNil(feed.resumeMs)
        feed.receive(Data([1, 0, 0x05 | 0x08, 5, 0, 0, 0, 0, 0, 0, 1, 0x67]))  // config: not a resume point
        XCTAssertNil(feed.resumeMs)
        feed.receive(Data([2, 0, 0x07, 9, 0, 0, 0, 0, 0, 0, 1, 0x65]))  // IDR stamped 9
        XCTAssertEqual(feed.resumeMs, 9)
        decoder.onError?("decode failed")
        try await Task.sleep(for: .milliseconds(25))
        XCTAssertNil(feed.resumeMs)
    }

    func testAResentGOPIsThinnedAndItsLastFrameStillShows() {
        let decoder = H264Decoder()
        var frames: [Int] = []
        decoder.onFrame = { frames.append(Int($0.unit.boardMs)) }
        var buffer: CVPixelBuffer?
        CVPixelBufferCreate(nil, 16, 16, kCVPixelFormatType_32BGRA, nil, &buffer)
        let done = expectation(description: "the held last frame comes out")
        decoder.queue.async {
            for i in 1...50 {  // a burst, as when the board resends the GOP
                decoder.emitThinned(buffer!, ms: 1, unit: AccessUnit(data: Data([1]), idr: false, config: false, snap: false,
                                                                     boardMs: UInt32(i)))
            }
            decoder.queue.asyncAfter(deadline: .now() + H264Decoder.emitGap * 2) { done.fulfill() }
        }
        wait(for: [done], timeout: 2)
        XCTAssertEqual(frames.first, 1)
        XCTAssertEqual(frames.last, 50)
        XCTAssertLessThanOrEqual(frames.count, 3)
    }

    func testStoppingSnapDoesNotWaitForABlockedDecoderQueue() async {
        let decoder = H264Decoder()
        decoder.queue.suspend()
        defer { decoder.queue.resume() }
        let device = FrameDevice(), feed = VideoFeed(decoder: decoder)
        feed.device = device
        let waiting = Task { try await feed.snap(decodeWait: 10) }
        await Task.yield()
        waiting.cancel()
        let stopped = expectation(description: "Cancelled while the decoder queue is still blocked")
        Task {
            do {
                _ = try await waiting.value
                XCTFail("Cancellation must leave the frame wait")
            } catch {
                XCTAssertTrue(error is CancellationError)
            }
            stopped.fulfill()
        }
        await fulfillment(of: [stopped], timeout: 1)
    }
}

/// The harness's `-freeze-video SECONDS [stall|frozen|black]` (debug builds only): how each mode stops the video, so
/// FrameLag's frozen ask and BlackStall can be reproduced on a test phone.
/// `-video-reconnect` counts the frames shown after it that are not the still screen before it.
final class HarnessReconnectTests: XCTestCase {
    func testOnlyFramesOtherThanTheScreenBeforeCount() {
        let before = Data([1]), same = Data([1]), older = Data([2])
        XCTAssertEqual(HarnessReconnect.summary(before: before, shown: [] , changed: { $0 != $1 }), "0 frames shown, 0 of them not the screen before")
        XCTAssertEqual(HarnessReconnect.summary(before: before, shown: [older, same], changed: { $0 != $1 }),
                       "2 frames shown, 1 of them not the screen before")
    }
}

@MainActor final class HarnessFreezeTests: XCTestCase {
    override func tearDown() { VideoFeed.harnessFreeze = .init(); super.tearDown() }

    func testStallDropsFramesButSnapsStillGoToTheBoard() async {
        let device = FrameDevice(), feed = VideoFeed()
        feed.device = device
        feed.show(Data([1]), width: 10, height: 20)
        feed.harnessFreeze(60, mode: .stall)
        var sent: [String] = []
        device.onSend = { sent.append($0) }
        feed.show(Data([2]), width: 10, height: 20)
        XCTAssertEqual(feed.frame, Data([1]), "a decoded frame is dropped")
        _ = try? await feed.snap(decodeWait: 0.02)
        XCTAssertEqual(sent, ["snap"])
        XCTAssertFalse(feed.frozen)
    }

    func testFrozenRefusesTheFirstSnapAndStaysFrozenUntilTheEnd() async {
        let device = FrameDevice(), feed = VideoFeed()
        feed.device = device
        feed.show(Data([1]), width: 10, height: 20)
        feed.harnessFreeze(60, mode: .frozen)
        XCTAssertFalse(feed.frozen, "only a snap finds the buffer frozen")
        var sent: [String] = []
        device.onSend = { sent.append($0) }
        do {
            _ = try await feed.snap(decodeWait: 0.02)
            XCTFail("the snap must get the board's frozen answer")
        } catch {
            XCTAssertTrue(error.localizedDescription.contains("video frozen"))
        }
        XCTAssertEqual(sent, [], "answered as the board would, not sent")
        XCTAssertTrue(feed.frozen)
        XCTAssertFalse(feed.live)
        VideoFeed.harnessFreeze.until = now() - 1
        XCTAssertFalse(feed.frozen, "the freeze's end ends it")
    }

    func testBlackShowsABlackFrameAndIsFrozenAtOnce() {
        let feed = VideoFeed()
        feed.show(ProtectedScreenTests.jpeg(gray: 0.5), width: 60, height: 130)
        feed.harnessFreeze(60, mode: .black)
        XCTAssertTrue(Vision.black(feed.frame ?? Data()))
        XCTAssertTrue(feed.frozen)
        feed.show(ProtectedScreenTests.jpeg(gray: 0.5), width: 60, height: 130)
        XCTAssertTrue(Vision.black(feed.frame ?? Data()), "frames after it are dropped")
    }

    func testTheBoardsOwnFrozenFlagStillCounts() {
        let feed = VideoFeed()
        feed.frozen = true
        XCTAssertTrue(feed.frozen)
        feed.frozen = false
        XCTAssertFalse(feed.frozen)
    }
}

@MainActor private final class FrameDevice: HIDDevice {
    var links = 1
    var connected = true
    var onSend: ((String) -> Void)?
    func send(_ command: String) async throws -> String { onSend?(command); return "ok" }
    func waitConnected(_ timeout: TimeInterval) async -> Bool { connected }
}

/// Wi-Fi video datagrams back in order (VideoReorder; docs/ble-protocol.md, "Wi-Fi video").
final class VideoReorderTests: XCTestCase {
    func d(_ seq: UInt16) -> Data { Data([UInt8(seq & 0xff), UInt8(seq >> 8), 0, 0xAB]) }
    func seqs(_ chunks: [Data]) -> [UInt16] { chunks.map { UInt16($0[0]) | UInt16($0[1]) << 8 } }

    func testInOrderPassesThroughAndDuplicatesAreDropped() {
        var r = VideoReorder()
        XCTAssertEqual(seqs(r.add(d(7), at: 0).chunks), [7])
        XCTAssertEqual(seqs(r.add(d(8), at: 0).chunks), [8])
        XCTAssertEqual(r.add(d(8), at: 0).chunks, [])  // duplicate (a resend that came anyway)
        XCTAssertEqual(r.add(d(3), at: 0).chunks, [])  // late
        XCTAssertEqual(r.nacks, 0)
    }

    func testGapIsNackedAndFilledInOrder() {
        var r = VideoReorder()
        _ = r.add(d(10), at: 0)
        let out = r.add(d(13), at: 0.01)
        XCTAssertEqual(out.chunks, [])
        XCTAssertEqual(out.requests, [.nack(11, 12)])
        XCTAssertEqual(r.add(d(14), at: 0.02).requests, [])  // same gap: no second nack yet
        XCTAssertEqual(seqs(r.add(d(12), at: 0.03).chunks), [])
        XCTAssertEqual(seqs(r.add(d(11), at: 0.04).chunks), [11, 12, 13, 14])
        XCTAssertEqual(r.recovered, 1)
        XCTAssertEqual(r.tick(at: 1).requests, [])
    }

    func testRenacksThenGivesUpWithResync() {
        var r = VideoReorder()
        _ = r.add(d(1), at: 0)
        _ = r.add(d(4), at: 0)
        XCTAssertEqual(r.tick(at: 0.05).requests, [])
        XCTAssertEqual(r.tick(at: 0.09).requests, [.nack(2, 3)])
        XCTAssertEqual(r.tick(at: 0.15).requests, [])
        XCTAssertEqual(r.tick(at: 0.18).requests, [.nack(2, 3)])  // asked again while the link is congested
        let out = r.tick(at: 1.0)
        XCTAssertEqual(out.requests, [.resync])
        XCTAssertEqual(seqs(out.chunks), [4])  // delivered past the hole; the assembler waits for the IDR
        XCTAssertEqual(r.lost, 1)
        XCTAssertEqual(seqs(r.add(d(5), at: 1.1).chunks), [5])
    }

    func testResyncsAtMostOnceEveryTwoSeconds() {
        var r = VideoReorder()
        _ = r.add(d(1), at: 0)
        _ = r.add(d(3), at: 0)
        XCTAssertEqual(r.tick(at: 1.0).requests, [.resync])
        _ = r.add(d(5), at: 1.1)  // the resent GOP loses a chunk too
        XCTAssertFalse(r.tick(at: 2.2).requests.contains(.resync))  // still nacking, no second restart yet
        XCTAssertEqual(r.tick(at: 3.0).requests, [.resync])
    }

    func testSeqWrapAndANewGapBehindTheFilledOne() {
        var r = VideoReorder()
        _ = r.add(d(65534), at: 0)
        XCTAssertEqual(r.add(d(1), at: 0).requests, [.nack(65535, 0)])
        _ = r.add(d(3), at: 0)
        let filled = r.add(d(65535), at: 0.02)
        XCTAssertEqual(seqs(filled.chunks), [65535])
        XCTAssertEqual(filled.requests, [.nack(0, 0)])  // the rest of the hole, asked for again at once
        let out = r.add(d(0), at: 0.03)
        XCTAssertEqual(seqs(out.chunks), [0, 1])
        XCTAssertEqual(out.requests, [.nack(2, 2)])  // 2 is still missing before 3
    }

    func testBoardRestartFarAheadStartsOver() {
        var r = VideoReorder()
        _ = r.add(d(100), at: 0)
        XCTAssertEqual(seqs(r.add(d(30000), at: 0).chunks), [30000])
    }
}

@MainActor final class StillScreenTests: XCTestCase {
    override func setUp() async throws { StepWaits.reset(); StepWaits.lastMoving = -1000; StepWaits.movingSteps = 0 }
    override func tearDown() async throws { StepWaits.reset(); StepWaits.lastMoving = -1000; StepWaits.movingSteps = 0 }

    /// A screen that changes on every frame (a video playing): one full wait per step, then short ones.
    func testMovingScreenWaitsInFullOncePerStep() async {
        let screen = FakeStillScreen()
        let feeding = Task { while !Task.isCancelled { screen.changed = now(); try? await Task.sleep(nanoseconds: 50_000_000) } }
        defer { feeding.cancel() }
        var start = now()
        await screen.settled(quiet: 0.5, least: 0.3, most: 3)
        XCTAssertGreaterThan(now() - start, 2.9)
        XCTAssertTrue(StepWaits.moving)
        start = now()
        await screen.settled()
        await screen.settled(quiet: 0.5, least: 1.0, most: 4)
        XCTAssertLessThan(now() - start, 2 * StepWaits.movingCap + 0.5)
        XCTAssertGreaterThan(StepWaits.settle, 3.5)
        StepWaits.reset()  // the next step: the screen was moving a moment ago, so its first wait is shorter
        start = now()
        await screen.settled(quiet: 0.5, least: 0.3, most: 3)
        XCTAssertLessThanOrEqual(now() - start, StepWaits.recentCap + 0.4)
        XCTAssertTrue(StepWaits.moving || StepWaits.alwaysMoving, "and the later waits of that step are short again")
        StepWaits.reset()
        StepWaits.lastMoving = -1000  // long after, on another screen (a still moment ended the streak): a full wait again
        StepWaits.movingSteps = 0
        start = now()
        await screen.settled(quiet: 0.5, least: 0.3, most: 3)
        XCTAssertGreaterThan(now() - start, 2.9)
    }

    /// A screen that has not stood still for two steps (a game): from the third step on, the first wait is short
    /// too (2026-11-26, Kingdom Rush: 3-7 s per step); a still moment ends that.
    func testAScreenThatNeverStopsGetsShortWaitsFromTheFirst() async {
        let screen = FakeStillScreen()
        let feeding = Task { while !Task.isCancelled { screen.changed = now(); try? await Task.sleep(nanoseconds: 50_000_000) } }
        for _ in 0..<StepWaits.alwaysAfter {
            StepWaits.reset()
            await screen.settled(quiet: 0.5, least: 0.3, most: 3)
        }
        XCTAssertTrue(StepWaits.alwaysMoving)
        StepWaits.reset()
        let start = now()
        await screen.settled(quiet: 0.5, least: 0.3, most: 3)
        XCTAssertLessThan(now() - start, StepWaits.movingCap + 0.4)
        feeding.cancel()
        screen.changed = now() - 10  // it stands still now
        await screen.settled(quiet: 0.5, least: 0.3, most: 3)
        XCTAssertFalse(StepWaits.alwaysMoving)
    }

    /// A short wait that runs out (the pointer's own small caps) says nothing about the screen.
    func testShortTimeoutDoesNotCapLaterWaits() async {
        let screen = FakeStillScreen()
        let feeding = Task { while !Task.isCancelled { screen.changed = now(); try? await Task.sleep(nanoseconds: 50_000_000) } }
        await screen.settled(quiet: 0.5, least: 0.3, most: 1)
        feeding.cancel()
        XCTAssertFalse(StepWaits.moving)
    }

    /// A screen that goes still is not capped: it settles as before, and a still one stays quick.
    func testSettlingScreenIsNotMarkedMoving() async {
        let screen = FakeStillScreen()
        screen.changed = now()
        let start = now()
        await screen.settled()
        XCTAssertLessThan(now() - start, 1.5)
        XCTAssertFalse(StepWaits.moving)
    }

    /// AirPlay repeats a still screen: the same image again must not count as a change, or `settled` never ends.
    func testRepeatedImageDoesNotCountAsAChange() async throws {
        let feed = VideoFeed()
        feed.show(Data([1, 2, 3]), width: 10, height: 20)
        try await Task.sleep(nanoseconds: 50_000_000)
        let first = feed.changed
        XCTAssertGreaterThan(first, 0)
        feed.show(Data([1, 2, 3]), width: 10, height: 20)
        try await Task.sleep(nanoseconds: 50_000_000)
        XCTAssertEqual(feed.changed, first)
        XCTAssertGreaterThan(feed.updated, first)
        feed.show(Data([4, 5, 6]), width: 10, height: 20)
        try await Task.sleep(nanoseconds: 50_000_000)
        XCTAssertGreaterThan(feed.changed, first)
    }

    func testSettledEndsWhileStillFramesKeepArriving() async {
        let screen = FakeStillScreen()
        let start = now()
        let feeding = Task { while !Task.isCancelled { screen.updated = now(); try? await Task.sleep(nanoseconds: 200_000_000) } }
        await screen.settled(quiet: 0.5, least: 0.3, most: 4)
        feeding.cancel()
        XCTAssertLessThan(now() - start, 1.5)
    }

    /// Frames that differ only at the pointer (it fades for seconds after a tap) are still; new content is not.
    func testSettledIgnoresThePointerButNotContent() async {
        let v = VisionTests(), spot = v.p(260, 856)
        func feeding(_ screen: FakeStillScreen, _ frames: [Data]) -> Task<Void, Never> {
            screen.frames = frames
            return Task {
                while !Task.isCancelled {
                    screen.changed = now()
                    try? await Task.sleep(nanoseconds: 100_000_000)
                }
            }
        }
        func took(_ frames: [Data], ignoring: [CGPoint]) async -> Double {
            let screen = FakeStillScreen(), start = now(), feed = feeding(screen, frames)
            await screen.settled(quiet: 0.5, least: 0.3, most: 2, ignoring: ignoring)
            feed.cancel()
            return now() - start
        }
        let fading = [v.screen(pointer: (260, 856)), v.screen()]
        let x = await took(fading, ignoring: [spot])
        XCTAssertLessThan(x, 1.2)
        let y = await took(fading, ignoring: [])
        XCTAssertGreaterThan(y, 1.9)  // without spots: as before, any new frame
        let z = await took([v.screen(), v.screen(button: true)], ignoring: [spot])
        XCTAssertGreaterThan(z, 1.9)
    }
}

@MainActor private final class FakeStillScreen: ScreenSource {
    var live = true
    /// When set, every read shows the next of these: a check never sees the frame it saw last. (Fed on a timer, a
    /// slow CI runner checked in step with the feed, always saw the same frame and called changing content still.)
    var frames: [Data] = []
    private var reads = 0
    private var shown: Data? = Data([0xff, 0xd8])
    var frame: Data? {
        get {
            guard !frames.isEmpty else { return shown }
            reads += 1
            return frames[(reads - 1) % frames.count]
        }
        set { shown = newValue }
    }
    var updated = 0.0
    var changed = now() - 10
    var capturedAt = 0.0
    var aspect = 0.46
}

@MainActor final class WifiVideoFeedTests: XCTestCase {
    /// Shuffled datagrams with one loss, put back in order by VideoReorder, rebuild every access unit.
    func testReorderedDatagramsReachTheAssemblerInOrder() {
        let t = VideoTests()
        let chunks = [t.chunk(0, [.start, .end, .config], t.sps, ms: 1), t.chunk(1, [.start, .idr], Array(t.idr[0..<5]), ms: 2),
                      t.chunk(2, [.end, .idr], Array(t.idr[5...])), t.chunk(3, [.start, .end], t.p, ms: 3)]
        var r = VideoReorder(), a = VideoAssembler(), units: [AccessUnit] = []
        for (i, c) in [chunks[0], chunks[2], chunks[3], chunks[1]].enumerated() {
            for x in r.add(c, at: Double(i) * 0.01).chunks { if let u = a.add(x) { units.append(u) } }
        }
        XCTAssertEqual(units.map(\.config), [true, false, false])
        XCTAssertEqual(units[1].data, Data(t.idr))
        XCTAssertEqual(a.drops, 0)
    }
}

/// The model's copy: an iPhone's 540 px on its short side (wide in portrait, high in landscape); an iPad's within a pixel budget, untouched below it.
final class ModelImageTests: XCTestCase {
    func testIPhoneCopyIs540Wide() throws {
        XCTAssertEqual(try Self.shrunk(718, 1560, nil)[0], 540, accuracy: 1)
        let turned = try Self.shrunk(1560, 718, nil)  // a landscape app: 540 on the short side, as many pixels as portrait
        XCTAssertEqual(turned[1], 540, accuracy: 1)
        XCTAssertEqual(turned[0], 1173, accuracy: 2)
    }

    func testIPadCopyKeepsAPixelBudget() throws {
        let pad = ModelImage.padPixels
        for (w, h) in [(1200, 834), (834, 1200), (1440, 1000)] {
            let out = try Self.shrunk(w, h, pad)
            XCTAssertLessThanOrEqual(out[0] * out[1], pad + 2000, "\(w)x\(h)")
            XCTAssertGreaterThan(out[0] * out[1], pad * 95 / 100, "\(w)x\(h)")
            XCTAssertEqual(Double(out[0]) / Double(out[1]), Double(w) / Double(h), accuracy: 0.01)
        }
        XCTAssertLessThan(Double(pad), 1.2 * 540 * 1170, "about an iPhone's 540x1170, not much more")
        let stream = try Self.jpeg(720, 500)
        XCTAssertEqual(ModelImage.shrink(stream, maxPixels: pad), stream, "within the budget: no second JPEG pass")
    }

    static func shrunk(_ w: Int, _ h: Int, _ budget: Int?) throws -> [Int] {
        let small = ModelImage.shrink(try jpeg(w, h), maxPixels: budget)
        let src = try XCTUnwrap(CGImageSourceCreateWithData(small as CFData, nil))
        let props = try XCTUnwrap(CGImageSourceCopyPropertiesAtIndex(src, 0, nil) as? [CFString: Any])
        return [try XCTUnwrap(props[kCGImagePropertyPixelWidth] as? Int), try XCTUnwrap(props[kCGImagePropertyPixelHeight] as? Int)]
    }

    static func jpeg(_ w: Int, _ h: Int) throws -> Data {
        let ctx = try XCTUnwrap(CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0,
                                          space: CGColorSpaceCreateDeviceRGB(),
                                          bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue))
        for i in 0..<40 {  // detail, so the smaller copy is smaller in bytes too and gets used
            ctx.setFillColor(red: CGFloat(i % 7) / 7, green: CGFloat(i % 5) / 5, blue: CGFloat(i % 3) / 3, alpha: 1)
            ctx.fill(CGRect(x: (i * 37) % w, y: (i * 53) % h, width: w / 5, height: h / 9))
        }
        let out = NSMutableData()
        let dest = try XCTUnwrap(CGImageDestinationCreateWithData(out, "public.jpeg" as CFString, 1, nil))
        CGImageDestinationAddImage(dest, try XCTUnwrap(ctx.makeImage()), [kCGImageDestinationLossyCompressionQuality: 1.0] as CFDictionary)
        XCTAssertTrue(CGImageDestinationFinalize(dest))
        return out as Data
    }
}

/// The `vdiag` line: one per 5 s window while a run goes, counts from zero each window (BLE vs USB HID freezes).
final class VideoDiagTests: XCTestCase {
    func testOneLinePerWindowWithItsOwnCounts() {
        var d = VideoDiag()
        XCTAssertNil(d.tick(at: 100, active: true, hid: "ble", via: "wifi", frozen: false), "the first tick opens the window")
        d.units += 3
        d.seqDrops += 2
        d.shown(at: 101)
        d.shown(at: 101.2)
        d.shown(at: 103.7)
        d.decodeError()
        d.sessionLost()
        XCTAssertNil(d.tick(at: 104, active: true, hid: "ble", via: "wifi", frozen: false))
        XCTAssertEqual(d.tick(at: 105, active: true, hid: "ble", via: "wifi", frozen: true),
                       "vdiag: hid ble via wifi, 5 s: units 3, frames 3, max frame gap 2.5 s, frame age 1.3 s, seq drops 2, decode errors 1, session lost 1, fz 1")
        // nothing shown in the next window: the gap is the frame's age, the counts start over
        XCTAssertEqual(d.tick(at: 110, active: true, hid: "usb", via: "ble", frozen: false),
                       "vdiag: hid usb via ble, 5 s: units 0, frames 0, max frame gap 6.3 s, frame age 6.3 s, seq drops 0, decode errors 0, session lost 0, fz 0")
    }

    func testNoLineWithoutARunAndNoFrameYet() {
        var d = VideoDiag()
        XCTAssertNil(d.tick(at: 0, active: false, hid: "ble", via: "wifi", frozen: false))
        XCTAssertNil(d.tick(at: 10, active: false, hid: "ble", via: "wifi", frozen: false))
        XCTAssertNil(d.tick(at: 20, active: true, hid: "ble", via: "wifi", frozen: false))
        XCTAssertEqual(d.tick(at: 26, active: true, hid: "ble", via: "wifi", frozen: false),
                       "vdiag: hid ble via wifi, 6 s: units 0, frames 0, max frame gap 6.0 s, frame age -, seq drops 0, decode errors 0, session lost 0, fz 0")
        XCTAssertNil(d.tick(at: 27, active: false, hid: "ble", via: "wifi", frozen: false), "the run ended")
        XCTAssertNil(d.tick(at: 40, active: true, hid: "ble", via: "wifi", frozen: false), "a new run opens a new window")
    }

    func testHIDTransportFromStatus() throws {
        XCTAssertEqual(try XCTUnwrap(BoardStatus.decode(Data(#"{"usb":"ok"}"#.utf8))).hidTransport, "usb")
        XCTAssertEqual(try XCTUnwrap(BoardStatus.decode(Data(#"{"hid":"ok","usb":"off"}"#.utf8))).hidTransport, "ble")
        XCTAssertEqual(try XCTUnwrap(BoardStatus.decode(Data(#"{"hidm":"usb","usb":"ok"}"#.utf8))).hidTransport, "usb")
        XCTAssertEqual(try XCTUnwrap(BoardStatus.decode(Data(#"{"hidm":"ble","hid":"ok"}"#.utf8))).hidTransport, "ble")
    }

    func testBusySpotLearnsOnlyARepeatingSmallSpot() {
        var spot = BusySpot()
        let banner = CGRect(x: 0.4, y: 0.3, width: 0.12, height: 0.12)  // a spinner or small ad: at most 2% of the screen
        XCTAssertNil(spot.repeating([banner]))  // the first two changes there still count
        XCTAssertNil(spot.repeating([banner.offsetBy(dx: 0.01, dy: 0)]))
        XCTAssertEqual(spot.repeating([banner])?.contains(banner), true)
        var toggle = BusySpot()  // a button-size change over 2% (a switch flipped by the run) is never set aside
        let row = CGRect(x: 0.05, y: 0.3, width: 0.9, height: 0.15)
        XCTAssertNil(toggle.repeating([row])); XCTAssertNil(toggle.repeating([row])); XCTAssertNil(toggle.repeating([row]))
        var other = BusySpot()  // different places each time: a page loading, nothing set aside
        XCTAssertNil(other.repeating([CGRect(x: 0, y: 0.1, width: 0.2, height: 0.1)]))
        XCTAssertNil(other.repeating([CGRect(x: 0, y: 0.5, width: 0.2, height: 0.1)]))
        XCTAssertNil(other.repeating([CGRect(x: 0.6, y: 0.8, width: 0.2, height: 0.1)]))
        var big = BusySpot()  // a big change in between resets the count
        XCTAssertNil(big.repeating([banner])); XCTAssertNil(big.repeating(nil))
        XCTAssertNil(big.repeating([banner])); XCTAssertNil(big.repeating([banner]))
        var caret = BusySpot()  // a blinking caret: set aside at its second change
        let bar = CGRect(x: 0.3, y: 0.2, width: 0.01, height: 0.04)
        XCTAssertNil(caret.repeating([bar]))
        XCTAssertNotNil(caret.repeating([bar]))
        var wide = BusySpot()  // a spot over a fifth of the screen is never set aside
        let video = CGRect(x: 0, y: 0.2, width: 1, height: 0.3)
        for _ in 0..<4 { XCTAssertNil(wide.repeating([video])) }
    }
}
