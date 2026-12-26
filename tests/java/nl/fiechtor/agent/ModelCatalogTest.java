package nl.fiechtor.agent;

import java.util.*;

public class ModelCatalogTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    public static void main(String[] args) {
        String providersJson = "{\"id\":\"1\",\"type\":\"response\",\"command\":\"get_providers\",\"success\":true,\"data\":{\"providers\":["
            + "{\"id\":\"openrouter\",\"name\":\"OpenRouter\",\"origin\":\"builtin\",\"extension\":false,\"configured\":true,"
            + "\"authSource\":\"environment\",\"apiKey\":{\"name\":\"OpenRouter API key\",\"env\":[]},"
            + "\"oauth\":{\"name\":\"OpenRouter OAuth\",\"loginLabel\":\"Sign in with OpenRouter\"},"
            + "\"models\":[{\"id\":\"m1\",\"name\":\"Model One\",\"reasoning\":true,\"input\":[\"text\",\"image\"],\"contextWindow\":128000},"
            + "{\"id\":\"m2\",\"name\":\"Unavailable\",\"reasoning\":false,\"input\":[\"text\"],\"contextWindow\":64000}],"
            + "\"available\":[\"m1\"]},"
            + "{\"id\":\"openai-codex\",\"name\":\"OpenAI Codex\",\"origin\":\"builtin\",\"extension\":false,\"configured\":false,"
            + "\"oauth\":{\"name\":\"OpenAI (ChatGPT Plus/Pro)\",\"subscription\":true},\"models\":[],\"available\":[]}]}}";
        List<ModelCatalog.Provider> ps = ModelCatalog.parseProviders(providersJson);
        check(ps != null && ps.size() == 2, "parses two providers");
        ModelCatalog.Provider or = ps.get(0);
        equal("OpenRouter", or.name, "provider name");
        equal("OpenRouter API key", or.apiKeyLabel, "api key label");
        check(or.canSignInWithKey(), "API key provider can sign in with a key");
        check(or.hasOAuth && !or.oauthSubscription, "OAuth flags kept");
        equal(2, or.models.size(), "all models parsed");
        equal("m1", or.models.get(0).id, "model id");
        check(or.models.get(0).reasoning, "reasoning flag");
        equal(128000L, or.models.get(0).contextWindow, "context window");
        equal("m1", ModelCatalog.visibleModels(or).get(0).id, "available filter keeps usable");
        equal(1, ModelCatalog.visibleModels(or).size(), "unavailable model hidden when available list exists");
        check(!ps.get(1).canSignInWithKey() && ps.get(1).hasOAuth && ps.get(1).oauthSubscription, "OAuth-only provider is known but hidden from key sign-in");
        equal(0, ModelCatalog.searchProviders(ps, "nope").size(), "search filtres providers");
        equal(1, ModelCatalog.searchProviders(ps, "openrouter").size(), "search matches name/id");
        equal(1, ModelCatalog.searchModels(or.models, "model one").size(), "search matches model name");
        equal(2, ModelCatalog.searchModels(or.models, "").size(), "empty search shows all");

        String modelsJson = "{\"id\":\"2\",\"type\":\"response\",\"command\":\"get_available_models\",\"success\":true,\"data\":{\"models\":["
            + "{\"type\":\"chat\",\"id\":\"m1\",\"name\":\"Model One\",\"provider\":\"openrouter\",\"reasoning\":true,"
            + "\"thinkingLevelMap\":{\"off\":null,\"low\":\"low\"},\"input\":[\"text\"],\"contextWindow\":128000},"
            + "{\"type\":\"classifier\",\"id\":\"c\",\"provider\":\"openrouter\"},"
            + "{\"type\":\"chat\",\"id\":\"no-reason\",\"provider\":\"openrouter\",\"reasoning\":false,\"input\":[\"text\"],\"contextWindow\":1},"
            + "{\"type\":\"chat\",\"id\":\"off-none\",\"provider\":\"openrouter\",\"reasoning\":true,"
            + "\"thinkingLevelMap\":{\"off\":\"none\",\"xhigh\":\"xhigh\"},\"input\":[\"text\"],\"contextWindow\":1},"
            + "{\"type\":\"chat\",\"id\":\"no-off-value\",\"provider\":\"openrouter\",\"reasoning\":true,"
            + "\"thinkingLevelMap\":{\"low\":\"low\",\"high\":\"high\"},\"input\":[\"text\"],\"contextWindow\":1}]}}";
        Map<String,Map<String,ModelCatalog.Model>> details = ModelCatalog.parseAvailableModels(modelsJson);
        check(details != null && details.get("openrouter").size() == 4, "classifier omitted from chat details");
        check(!details.get("openrouter").get("m1").thinkingLevels.contains("off"), "model without off hides off");
        equal(Collections.singletonList("off"), details.get("openrouter").get("no-reason").thinkingLevels, "non-reasoning model only off");
        check(details.get("openrouter").get("off-none").thinkingLevels.contains("off"), "explicit off value keeps off");
        check(details.get("openrouter").get("off-none").thinkingLevels.contains("xhigh"), "explicit xhigh kept");
        check(!details.get("openrouter").get("off-none").thinkingLevels.contains("max"), "unmapped max hidden");
        check(details.get("openrouter").get("no-off-value").thinkingLevels.contains("off"),
            "listed reasoning model with no off key still offers off");
        check(details.get("openrouter").get("no-off-value").thinkingLevels.contains("low")
            && details.get("openrouter").get("no-off-value").thinkingLevels.contains("high"),
            "other mapped levels stay offered with off");
        check(ModelCatalog.offersOff(details.get("openrouter").get("off-none")), "explicit off value offers off");
        check(ModelCatalog.offersOff(details.get("openrouter").get("no-off-value")), "missing off key offers off");
        check(ModelCatalog.offersOff(details.get("openrouter").get("no-reason")), "non-reasoning model offers off");
        check(!ModelCatalog.offersOff(details.get("openrouter").get("m1")), "explicit null off hides off");
        ModelCatalog.Model merged = ModelCatalog.mergeDetail(or.models.get(0), details.get("openrouter").get("m1"));
        equal(details.get("openrouter").get("m1").thinkingLevels, merged.thinkingLevels, "detail merges thinking levels");

        List<ModelCatalog.Field> azure = ModelCatalog.fieldsFor("azure");
        equal(1, azure.size(), "Azure asks one extra field");
        equal("endpoint", azure.get(0).key, "Azure endpoint key");
        equal(2, ModelCatalog.fieldsFor("cloudflare-ai-gateway").size(), "Cloudflare AI Gateway asks two fields");
        equal(1, ModelCatalog.fieldsFor("cloudflare-workers-ai").size(), "Cloudflare Workers AI asks one field");
        equal(1, ModelCatalog.fieldsFor("amazon-bedrock").size(), "Bedrock asks region");
        equal(0, ModelCatalog.fieldsFor("google-vertex").size(), "Vertex with API key asks no extra field");
        equal(0, ModelCatalog.fieldsFor("openrouter").size(), "normal provider asks no extra field");

        boolean rejected = false;
        try { ModelCatalog.normalizeFields("azure", new LinkedHashMap<String,String>()); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "required extra field enforced");
        LinkedHashMap<String,String> in = new LinkedHashMap<>();
        in.put("endpoint", "  https://res.openai.azure.com/  ");
        equal("https://res.openai.azure.com", ModelCatalog.normalizeFields("azure", in).get("endpoint"), "extra field trimmed and https URL normalized");
        in.put("endpoint", "http://res.openai.azure.com");
        rejected = false;
        try { ModelCatalog.normalizeFields("azure", in); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "Azure endpoint rejects plain http");
        in.put("endpoint", "HTTPS://res.openai.azure.com/");
        equal("https://res.openai.azure.com", ModelCatalog.normalizeFields("azure", in).get("endpoint"), "Azure https scheme canonicalized");
        in.put("endpoint", "ftp://res.openai.azure.com");
        rejected = false;
        try { ModelCatalog.normalizeFields("azure", in); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "Azure endpoint rejects other schemes");
        in.put("endpoint", "bad\nvalue");
        rejected = false;
        try { ModelCatalog.normalizeFields("azure", in); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "control characters rejected in extra field");

        LinkedHashMap<String,String> f = new LinkedHashMap<>();
        f.put("endpoint", "https://res.openai.azure.com/");
        equal("https://res.openai.azure.com", ModelCatalog.extraEnv("azure", f).get("AZURE_OPENAI_BASE_URL"), "Azure base URL env");
        f.put("endpoint", "my-resource");
        equal("my-resource", ModelCatalog.extraEnv("azure", f).get("AZURE_OPENAI_RESOURCE_NAME"), "Azure resource name env");
        f.clear(); f.put("region", "us-east-1");
        equal("us-east-1", ModelCatalog.extraEnv("amazon-bedrock", f).get("AWS_REGION"), "Bedrock region env");
        f.clear(); f.put("account", "acc"); f.put("gateway", "gw");
        Map<String,String> cf = ModelCatalog.extraEnv("cloudflare-ai-gateway", f);
        equal("acc", cf.get("CLOUDFLARE_ACCOUNT_ID"), "Cloudflare account env");
        equal("gw", cf.get("CLOUDFLARE_GATEWAY_ID"), "Cloudflare gateway env");
        check(ModelCatalog.extraEnv("google-vertex", f).isEmpty(), "Vertex needs no extra env");
        Collection<String> values = ModelCatalog.credentialValues("sk-key", f);
        check(values.contains("sk-key") && values.contains("acc") && values.contains("gw"), "credential values include key and extra fields");

        check(ModelCatalog.decisionProviderAllowed("openrouter", false), "OpenRouter allowed for routing");
        check(ModelCatalog.decisionProviderAllowed("github-copilot", false), "Copilot allowed for routing");
        check(ModelCatalog.decisionProviderAllowed("opencode-go", false), "OpenCode Go allowed for routing");
        check(ModelCatalog.decisionProviderAllowed("", true), "Custom allowed for routing");
        check(!ModelCatalog.decisionProviderAllowed("openai", false), "OpenAI not allowed for routing");
        check(!ModelCatalog.decisionProviderAllowed("cloudflare-workers-ai", false), "Cloudflare not allowed for routing");
        check(!ModelCatalog.decisionProviderAllowed("radius", false), "Radius not allowed for routing");
        check(!ModelCatalog.decisionProviderAllowed("opencode", false), "OpenCode Zen not offered without System One");
        check(!ModelCatalog.decisionProviderAllowed("vercel-ai-gateway", false), "Vercel not offered without System One");
        check(!ModelCatalog.decisionProviderAllowed("baseten", false), "Baseten not offered without System One");
        check(!ModelCatalog.decisionProviderAllowed("typesafe", false), "TypeSafe not offered without System One");
        equal("https://openrouter.ai/api/v1", ModelCatalog.decisionBase("openrouter"), "OpenRouter decisions base");
        equal("https://api.individual.githubcopilot.com/v1", ModelCatalog.decisionBase("github-copilot"), "Copilot decisions base");
        equal("https://opencode.ai/inference/go/openai/v1", ModelCatalog.decisionBase("opencode-go"), "OpenCode Go decisions base stays v0.10.0");
        equal("", ModelCatalog.decisionBase("opencode"), "dropped provider has no decisions base");
        equal("api.individual.githubcopilot.com", ModelCatalog.copilotApiHost("tid=x;proxy-ep=proxy.individual.githubcopilot.com;exp=1"),
            "Copilot token proxy host parsed");
        equal("api.ghe.example.com", ModelCatalog.copilotApiHost("proxy-ep=proxy.ghe.example.com;tid=x"), "enterprise Copilot host parsed");
        equal("", ModelCatalog.copilotApiHost("tok;proxy-ep=bad/host;"), "invalid Copilot host ignored");
        equal("https://api.individual.githubcopilot.com/v1",
            ModelCatalog.decisionBaseFor("github-copilot", false, "", "plain-token"), "Copilot token without proxy keeps default");
        equal("https://api.ghe.example.com/v1",
            ModelCatalog.decisionBaseFor("github-copilot", false, "", "proxy-ep=proxy.ghe.example.com;x=1"),
            "Copilot login decision base follows token endpoint");
        equal("https://custom.example/v1", ModelCatalog.decisionBaseFor("", true, "https://custom.example/v1", "tok"),
            "Custom decision base stays custom");
        equal("openrouter", ModelCatalog.legacyEngineId("OpenRouter"), "legacy OpenRouter id");
        equal("opencode-go", ModelCatalog.legacyEngineId("OpenCode Go"), "legacy OpenCode Go id");
        equal(null, ModelCatalog.legacyEngineId("Custom"), "legacy Custom stays custom");
        System.out.println("ModelCatalogTest: " + checks + " checks passed.");
    }
}
