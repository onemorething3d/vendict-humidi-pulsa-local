package io.github.onemorething3d.pulsa

import java.nio.charset.StandardCharsets

/*
 * Linking the humidifier to the RainMaker account (user-node mapping), the step the Vendict app does before
 * it hands over Wi-Fi and this app didn't (2026-12-06 17:01 "Node does not belong to user").
 * Vendict app 1.19.6 (decompiled 2026-12-08, project file analysis/vendict-1.19.6-account-mapping.md):
 *   1. cloud POST /v1/user/nodes/mapping/initiate  body {}            -> {"challenge", "request_id"}
 *   2. BLE "ch_resp": challenge (UTF-8 bytes) in, signature + node_id out
 *   3. cloud POST /v1/user/nodes/mapping/verify {"request_id","challenge_response"(lowercase hex),"node_id"}
 *      -> {"status":"success"}
 *   4. only then Wi-Fi
 * ch_resp protobuf (esp-rainmaker src/core/esp_rmaker_chal_resp.proto; Vendict's copy is named rmaker_misc,
 * same field numbers):
 *   RMakerChRespPayload { msg=1, status=2, cmdChallengeResponsePayload=10, respChallengeResponsePayload=11 }
 *     msg: TypeCmdChallengeResponse 0 · TypeRespChallengeResponse 1 · TypeCmdGetNodeID 2 · TypeRespGetNodeID 3
 *     status: Success 0 · Fail 1 · InvalidParam 2 · Disabled 3
 *   CmdCRPayload { bytes payload=1 }   RespCRPayload { bytes payload=1; string node_id=2 }
 */
object ChResp {
    const val ENDPOINT = "ch_resp"

    class Signed(val signature: ByteArray, val nodeId: String) {
        val hex: String get() = signature.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** msg 0 and status 0 are left out (proto3 defaults), as protobuf itself would. */
    fun request(challenge: String): ByteArray =
        Pb.encode(1 to 0, 2 to 0, 10 to Pb.encode(1 to challenge.toByteArray(StandardCharsets.UTF_8)))

    fun parse(resp: ByteArray): Signed = with(Pb) {
        val m = decode(resp)
        when (val st = m.num(2)) {
            0L -> Unit
            3L -> throw DeviceRefusedException("가습기가 계정 연결(챌린지 응답)을 꺼 두었어요")
            else -> throw ProtocolException("가습기가 챌린지에 서명하지 못했어요 (상태 $st)")
        }
        if (m.num(1) != 1L) throw ProtocolException("가습기 응답 종류가 달라요 (${m.num(1)})")
        val r = decode(m.bytes(11))
        val sig = r.bytes(1)
        val node = String(r.bytes(2), StandardCharsets.UTF_8)
        if (sig.isEmpty() || node.isEmpty()) throw ProtocolException("가습기 응답에 서명이나 node_id가 없어요")
        Signed(sig, node)
    }

    suspend fun sign(s: PulsaSession, challenge: String): Signed = parse(s.call(ENDPOINT, request(challenge)))
}
