# .proto 출처

| 파일 | ESP-IDF 경로 |
|---|---|
| constants.proto, session.proto, sec0.proto, sec1.proto, sec2.proto | `components/protocomm/proto/` |
| esp_local_ctrl.proto | `components/esp_local_ctrl/proto/` |

- ESP-IDF 태그 **v5.5.6**, 커밋 `880a203ae603d08a94d06aa01e0d6761958e5e9e` (원본 그대로, 수정 없음)
- 생성: `scripts/gen_proto.sh` — **protoc 36.0** (`libprotoc 36.0`) → Python protobuf 런타임 **7.36.x** 필요
  - HA 2026.11.3이 `protobuf==7.36.0`을 고정해서 여기에 맞췄어요.
  - 생성 코드는 런타임보다 새 버전이면 import가 실패해요. HA가 protobuf 메이저 버전을 올리면
    그 버전에 맞는 protoc로 `scripts/gen_proto.sh`를 다시 돌려요(`PROTOC=/경로/protoc`).
- 참고한 RainMaker 소스: `espressif/esp-rainmaker` master `338462752be076dc938c84136af8436271e8735d`
  (`components/esp_rainmaker/src/core/esp_rmaker_local_ctrl.c`)
