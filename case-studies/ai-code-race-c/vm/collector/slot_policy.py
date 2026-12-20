"""Pure helpers for the later slot gate; no file, credential or network access."""

import copy

PROVIDERS = {"claude-agent", "openai"}
FIXED_ENV = {
    "PATH", "LC_ALL", "HOME", "XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME",
    "XDG_STATE_HOME", "XDG_RUNTIME_DIR", "TMPDIR", "CLAUDE_CONFIG_DIR",
    "OPENCODE_CLAUDE_PATH", "OPENCODE_DISABLE_PROJECT_CONFIG", "OPENCODE_DISABLE_CLAUDE_CODE",
    "DISABLE_AUTOUPDATER", "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC", "ENABLE_CLAUDEAI_MCP_SERVERS",
}


def build(template, provider, config_dir):
    if provider not in PROVIDERS or not config_dir.startswith("/") or ".." in config_dir.split("/"):
        raise ValueError("invalid provider or slot configDir")
    result = copy.deepcopy(template)
    if result["policies"][1]["resource"] != "<SELECTED_PROVIDER_ONLY>":
        raise ValueError("unapproved provider placeholder")
    result["policies"][1]["resource"] = provider
    result["providers"]["claude-agent"]["settings"]["configDir"] = config_dir
    if provider == "openai":
        del result["providers"]["claude-agent"]
    return result


def scan(template, provider, config_dir, actual_config, actual_env, expected_env):
    # Match the entire approved values/keys, not just names such as *_API_KEY.
    # Never echo mismatches; either side may hold an unexpected secret.
    if not set(expected_env) <= FIXED_ENV or actual_env != expected_env:
        raise ValueError("environment differs from the credential-free allowlist")
    if actual_config != build(template, provider, config_dir):
        raise ValueError("config differs from the exact selected-provider envelope")
