"""The Maven release version build setting shared by publications and API references."""

VersionInfo = provider(fields = ["value"])

def _version_impl(ctx):
    return [VersionInfo(value = ctx.build_setting_value)]

release_version = rule(implementation = _version_impl, build_setting = config.string(flag = True))
