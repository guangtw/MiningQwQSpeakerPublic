package com.example.audio.soundfield;

import com.example.audio.SpeakerType;

/**
 * 声学辐射角色（全新声场系统，与 GUI 音箱类型映射）。
 */
public enum RadiatorRole {
    /** 全频主扩 / 线阵 */
    LINE_ARRAY,
    /** 超低音：低频全向 */
    SUBWOOFER,
    /** 高音：强指向高频 */
    TWEETER,
    /** 环绕：中全频、侧后包围 */
    SURROUND;

    public static RadiatorRole fromSpeakerType(SpeakerType type) {
        if (type == null) {
            return SURROUND;
        }
        return switch (type) {
            case LINE_ARRAY -> LINE_ARRAY;
            case SUBWOOFER -> SUBWOOFER;
            case TWEETER -> TWEETER;
            case SURROUND -> SURROUND;
        };
    }
}
