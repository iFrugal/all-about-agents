package com.lazydevs.agents.eval.judge;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Judge results cached on prompt hash, prompt version and model. */
public interface JudgeCache {
    Optional<JudgeResponse> get(String key);

    void put(String key, JudgeResponse response);

    static JudgeCache inMemory() {
        Map<String, JudgeResponse> m = new ConcurrentHashMap<>();
        return new JudgeCache() {
            @Override
            public Optional<JudgeResponse> get(String key) {
                return Optional.ofNullable(m.get(key));
            }

            @Override
            public void put(String key, JudgeResponse response) {
                m.put(key, response);
            }
        };
    }
}
