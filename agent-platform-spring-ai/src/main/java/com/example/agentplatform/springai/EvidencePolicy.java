package com.example.agentplatform.springai;

import com.example.agentplatform.core.EvidenceTrace;

public final class EvidencePolicy {

    public String answerOrBlock(String answer, EvidenceTrace trace, boolean required) {
        if (!required || trace.hasSuccessfulEvidence()) {
            return answer;
        }
        return "本次没有取得工具查询结果，不能把模型生成内容当作企业数据。";
    }

}
