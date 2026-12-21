package dev.agentrel.core.scoring;

import dev.agentrel.core.config.JudgeSpec;
import dev.agentrel.core.judge.JudgeGateway;

public record ScorerContext(JudgeGateway judge, JudgeSpec defaultJudge) {}
