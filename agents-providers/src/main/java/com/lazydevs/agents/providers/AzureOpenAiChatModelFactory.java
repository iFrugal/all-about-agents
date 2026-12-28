package com.lazydevs.agents.providers;

import java.util.Set;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.setup.AzureOpenAiCredentials;

import com.azure.identity.DefaultAzureCredentialBuilder;
import com.openai.azure.AzureOpenAIServiceVersion;

/** Azure OpenAI / Microsoft Foundry: the model part of an id is the deployment name. Key or Entra sign-in. */
public class AzureOpenAiChatModelFactory implements ChatModelFactory {

    @Override
    public Set<String> types() {
        return Set.of(ProviderConfig.AZURE);
    }

    @Override
    public ChatModel create(ProviderConfig p, String deployment, String apiKey) {
        var b = OpenAiChatOptions.builder().model(deployment).timeout(p.timeout()).maxRetries(0)
                .baseUrl(p.endpoint()).microsoftFoundry(true).deploymentName(deployment);
        if (p.apiVersion() != null) b.microsoftFoundryServiceVersion(AzureOpenAIServiceVersion.fromString(p.apiVersion()));
        if (p.entra()) {
            b.credential(AzureOpenAiCredentials.from(new DefaultAzureCredentialBuilder().build()));
        } else {
            b.apiKey(apiKey);
        }
        return new ParameterAdaptingChatModel(p.name() + ":" + deployment, new RetryingChatModel(OpenAiChatModel.builder().options(b.build()).build(), p.retries()));
    }
}
