# Ciacola agent plugin

This plugin teaches a coding agent how to work on Ciacola decks with the **installed app**. The agent does not
need this repository, Gradle or a Java runtime.

It has one skill, `ciacola-basics`. The skill explains how to find the program, edit a deck, check it, look at it,
and answer review comments from Ciacola Studio. It does not cover everything that a deck can do. The
[deck schema](../docs/DECK-SCHEMA.md) has the full format.

## Install it in Claude Code

You need the Ciacola app and a copy of this repository. If you do not have the copy yet, clone it:

```shell
git clone https://github.com/rock3r/ciacola.git
```

To try the plugin in one session, start Claude Code in the folder that contains the copy:

```shell
claude --plugin-dir ./ciacola/agent-plugin
```

To install it for all sessions, type these two commands in Claude Code. The folder is also a small marketplace
with this one plugin:

```text
/plugin marketplace add ./ciacola/agent-plugin
/plugin install ciacola@ciacola
```

Claude Code uses the skill when you talk about a Ciacola deck. You can also start it with
`/ciacola:ciacola-basics`.

## Other agent tools

`SKILL.md` follows the [Agent Skills](https://agentskills.io) format. Codex and Pi read skills in this format, and
both look in `~/.agents/skills/`. Copy the folder of the skill there:

```shell
mkdir -p ~/.agents/skills
cp -R ./ciacola/agent-plugin/skills/ciacola-basics ~/.agents/skills/
```

This comes from the documentation of Pi and the source code of Codex. Other tools may read the format too. We did not
check them.

## What was not tried

- Nobody has installed the plugin yet, in any tool. The layout and the field names come from the Claude Code
  documentation, and `claude plugin validate` accepts the folder.
- The commands were compared with the code of the command line tool, and a test keeps them in step. They were not run
  with a packaged app on macOS, Windows or Linux.
- On Windows, the program is built without a console. The pipe to `Out-Host` in the skill should make PowerShell wait
  and show the output. This was not tried.
