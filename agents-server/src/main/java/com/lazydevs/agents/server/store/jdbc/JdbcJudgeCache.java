package com.lazydevs.agents.server.store.jdbc;

import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.JudgeCache;
import com.lazydevs.agents.eval.judge.JudgeResponse;

/** Persistent judge cache: the same prompt, prompt version and model never costs twice. */
@Component
public class JdbcJudgeCache implements JudgeCache {

    private final JdbcClient jdbc;

    public JdbcJudgeCache(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<JudgeResponse> get(String key) {
        return jdbc.sql("select response_json from judge_cache where cache_key = ?").param(key.substring(0, 64))
                .query(String.class).optional().map(s -> Json.MAPPER.readValue(s, JudgeResponse.class));
    }

    @Override
    public void put(String key, JudgeResponse response) {
        try {
            jdbc.sql("insert into judge_cache (cache_key, response_json) values (?, ?)")
                    .params(key.substring(0, 64), Json.write(response)).update();
        } catch (DuplicateKeyException e) {
            // Another worker cached it first.
        }
    }
}
