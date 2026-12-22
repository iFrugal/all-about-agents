package com.lazydevs.agents.eval.scoring;

import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.judge.JudgeGateway;

public record ScorerContext(JudgeGateway judge, JudgeSpec defaultJudge) {}
