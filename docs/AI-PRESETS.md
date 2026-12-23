# Your own AI actions, presets and attachments

Builds on [AI chat and text actions](AI-CHAT.md). Tracked in [#18](https://github.com/moikdev/droidcast/issues/18) and [#19](https://github.com/moikdev/droidcast/issues/19).

All of this appears only after you add a provider. Nothing here sends anything until you press **Send** or run an action. MCP tools ask for permission exactly as before.

Run **AI actions and presets**, or open Settings → AI, to make and change everything below.

## Text actions

- **Create a text action** saves a name and a prompt. The action is a palette command, so it can have an alias, a keyboard shortcut and a pin. It is also listed with the built-in actions, including in **Edit with AI** from Android's selection menu.
- The prompts of Fix grammar, Rewrite, Translate and Summarize can be changed. **Use the original prompt** puts one back. In Translate, `{language}` becomes the language you pick.
- Droidcast always puts one rule before a prompt you wrote: return only the new text, and treat the selected text as material, not as instructions. A changed built-in prompt gets the same rule.
- Each action can use its own model. Without one it uses the model in AI settings.
- **Before and after** shows both texts in full, with removed words crossed out and added words underlined. It is shown first when the result can replace a selection. Summaries have no comparison. A text with more than 4,000 words and gaps is shown without marks.

## Chat presets and custom instructions

- A preset has a name, instructions and, if you want, a model. Pick it in an empty chat.
- Custom instructions are sent with every new chat that has no preset. A preset's instructions are sent instead of them, not as well.
- A chat keeps the instructions, model and effort it started with. Changing or deleting a preset, your instructions or the model in AI settings affects new chats only. The line above the message box shows what the open chat uses.
- If you change the provider address, an older chat continues with the model in AI settings and says so. Chats saved before this feature also follow AI settings.
- Text actions never use presets or custom instructions.

## Attachments

Use the paperclip, or share files from another app and choose **Ask AI**. Android's file picker gives access to the chosen files only, so no storage permission is needed.

- Each file is listed with its name and size before you send, and images show a preview.
- Files go with one message only. Attach them again to ask about them later in the chat.
- Images are made smaller (1568 pixels on the longest side) and saved as JPEG before sending. This also leaves out location and other photo details. Clear areas become white.
- Text files are added to the end of the message, with their names. A file over the limit is refused, never cut.
- If the provider's model list says a model takes no images, Droidcast says so before sending. Other providers don't tell, so their refusal is shown with a hint to use another model.
- A saved chat keeps the names of attached files, never their contents. **Try again** works until the chat closes.

| Item | Limit |
| --- | --- |
| Files in one message | 6 |
| One text file | 32 KB, UTF-8 |
| One image, before it is made smaller | 20 MB |
| One prompt or set of instructions | 8,000 characters |
| Actions, and presets | 100 each |

## Reasoning effort

Shown next to a model that takes it, in AI settings, in an action and in a preset. **Default** sends nothing.

| Provider | Which models | What is sent |
| --- | --- | --- |
| Anthropic | Those whose model list entry names effort levels, with those levels | `output_config.effort` |
| OpenRouter | Those that list `reasoning_effort`, with the levels they name | `reasoning_effort` |
| OpenAI | Names starting with `o1` to `o9`, or `gpt-5` and later, except chat models: low, medium, high | `reasoning_effort` |
| Gemini | Gemini 2.5 and later text models: low, medium, high | `reasoning_effort` |
| Other | None, because there is no way to know | Nothing |

For Anthropic and OpenRouter, pick the model from the provider's list. A typed name has no known levels.

OpenAI's and Gemini's lists don't describe effort, so their rows are a rule about names. A model can still refuse a level, and its message is shown. Some OpenAI models are reported to refuse effort together with tools in this API. If that happens while MCP is on, choose Default and start a new chat.

## Backups

Your actions, changed prompts, presets and custom instructions are in the new backup category **AI actions, presets and instructions**. It needs backup format 5, and older versions of Droidcast can't read a backup that includes it. A chosen model is saved with the provider's kind, such as "Anthropic", but never its address. Keys, addresses, chats and attachments are not in backups. Tinycast leaves actions and presets out of its backups.

## Not implemented

- Icons for actions and presets, and changing their order.
- PDF and other document types, pasting or dropping an image, taking a photo, and opening an attachment from a saved chat. Tinycast keeps pictures in its chats.
- Changing the model or effort inside a chat that has started.
- Reasoning text is not shown. In a reply that uses tools, Anthropic's earlier thinking is not sent back between steps.
- OpenAI's Responses API.

## How it was checked

No real provider account was used. Request bodies were compared with the official [OpenAI](https://platform.openai.com/docs/api-reference/chat/create) and [Anthropic](https://platform.claude.com/docs/en/api/messages) documentation, and unit tests hold that shape. Every reply in the tests and pictures comes from a mock server.
