# Your own AI actions, presets and attachments

Builds on [AI chat and text actions](AI-CHAT.md). Tracked in [#18](https://github.com/moikdev/droidcast/issues/18) and [#19](https://github.com/moikdev/droidcast/issues/19).

All of this appears only after you add a provider. Nothing here sends anything until you press **Send** or run an action. MCP tools ask for permission exactly as before.

Run **AI actions and presets**, or open Settings → AI, to make and change everything below.

## Text actions

- **Create a text action** saves a name and a prompt. The action is a palette command, so it can have an alias, a keyboard shortcut and a pin. It is also listed with the built-in actions, including in **Edit with AI** from Android's selection menu.
- The prompts of Fix grammar, Rewrite, Translate and Summarize can be changed. **Use the original prompt** puts one back. In Translate, `{language}` becomes the language you pick.
- Droidcast always puts one rule before a prompt you wrote: return only the new text, and treat the selected text as material, not as instructions. A changed built-in prompt gets the same rule.
- Each action can use its own model. Without one it uses the model in AI settings.
- A model chosen for an action or preset is used only with the kind of provider it was chosen for, such as Anthropic. The address is not compared: with **Other (OpenAI format)**, another server gets the same model name.
- **Before and after** shows both texts in full, with removed words crossed out and added words underlined. It is shown first when the result can replace a selection. Summaries have no comparison. A text with more than 4,000 words and gaps is shown without marks.

## Chat presets and custom instructions

- A preset has a name, instructions and, if you want, a model. Pick it in an empty chat. The choice stays with an unsent message when Android ends the app, and so does your choice of web search.
- With a provider that can search, a preset can start chats with [web search](AI-CHAT.md#web-search) on. You can still turn it off in the chat.
- Custom instructions are sent with every new chat that has no preset. A preset's instructions are sent instead of them, not as well.
- A chat keeps the instructions, model and effort it started with. Changing or deleting a preset, your instructions or the model in AI settings affects new chats only. The line above the message box shows what the open chat uses.
- If you change the provider address, an older chat continues with the model in AI settings and says so. Chats saved before this feature also follow AI settings.
- Text actions never use presets or custom instructions.

## Attachments

Use the paperclip, or share files from another app and choose **Ask AI**. Android's file picker gives access to the chosen files only, so no storage permission is needed.

- Each file is listed with its name and size before you send, and images show a preview.
- Files go with one message only. Attach them again to ask about them later in the chat.
- Images are made smaller (1568 pixels on the longest side) and saved as JPEG before sending. This also leaves out location and other photo details. Clear areas become white.
- PDF files are sent as they are, including any details stored in them such as the author. See [PDF files](#pdf-files).
- Text files are added to the end of the message, with their names. A file over the limit is refused, never cut.
- If the provider's model list says a model takes no images, Droidcast says so before sending. Other providers don't tell, so their refusal is shown with a hint to use another model. In a chat that has started, that takes a new chat.
- A saved chat keeps the names of attached files, never their contents. **Try again** works until the chat closes.

| Item | Limit |
| --- | --- |
| Files in one message | 6 |
| One text file | 32 KB, UTF-8 |
| One image, before it is made smaller | 20 MB |
| PDF files in one message | 10 MB and 100 pages together |
| One prompt or set of instructions | 8,000 characters |
| Actions, and presets | 100 each |

## PDF files

The model reads the PDF itself, both its text and its pictures. Droidcast checks the size, counts the pages on the device, and refuses a file that is damaged or needs a password.

| Provider | PDF files | What is sent |
| --- | --- | --- |
| OpenAI | Yes. Its model list doesn't say which models take them, so a refusal is shown with a hint. | A [`file` part](https://developers.openai.com/api/docs/guides/file-inputs) with the name and data |
| Anthropic | Unless its model list says no | A [`document` block](https://platform.claude.com/docs/en/build-with-claude/pdf-support) before the text |
| OpenRouter | Only models its list says take files. Pick the model from the list. | A [`file` part](https://openrouter.ai/docs/guides/overview/multimodal/pdfs), with the `native` reader so that no paid text reader is used |
| Gemini, Other | No. Their format for this address has no PDF part, or can't be known. | Nothing. Droidcast says so before sending. |

- 10 MB is Tinycast's limit for one message. 100 pages is Anthropic's limit for models with a smaller context. Tinycast has no page limit.
- The rules for pictures apply: the file goes with one message, only its name is saved, and **Try again** works until the chat closes. To count pages, Android needs a file for a moment. It is removed from storage before anything is written to it, so no copy stays.
- On Android 8, one damaged or locked PDF stops Android's reader until Droidcast restarts. Until then PDF files are attached without a page count, and the provider checks them.
- If you change the provider after attaching, Droidcast checks again before **Send** and **Try again**.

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

Your actions, changed prompts, presets and custom instructions are in the new backup category **AI actions, presets and instructions**. It needs backup format 6, and older versions of Droidcast can't read a backup that includes it. A chosen model is saved with the provider's kind, such as "Anthropic", but never its address. Keys, addresses, chats and attachments are not in backups. A preset's web search switch is left out too, so a restored preset never searches until you turn it on again. Tinycast leaves actions and presets out of its backups.

## Not implemented

- Keeping unsaved changes of an action, preset or instructions after Back or **Cancel**, or when Android ends the app. Rotation keeps them. Files you attached but didn't send are also gone when Android ends the app.
- Icons for actions and presets, and changing their order.
- Word files and other document types, pasting or dropping an image, taking a photo, and opening an attachment from a saved chat. Tinycast keeps pictures in its chats.
- Changing the model or effort inside a chat that has started.
- Reasoning text is not shown. In a reply that uses tools, Anthropic's earlier thinking and the pages it found with web search are not sent back between steps, so it may search again.
- OpenAI's Responses API, except for [web search](AI-CHAT.md#web-search).
- At 200% font size with the keyboard open and files attached, the top of the chat title is cut off.
- TalkBack reads both texts of a comparison, but doesn't say which words were added or removed.

## How it was checked

No real provider account was used. Request bodies were compared with the official [OpenAI](https://platform.openai.com/docs/api-reference/chat/create) and [Anthropic](https://platform.claude.com/docs/en/api/messages) documentation, and unit tests hold that shape. Every reply in the tests and pictures comes from a mock server.

The pictures show the real app, built from commit `3f2c9605`, on Android 16 (API 36) tablet emulators. The phone pictures use the same emulators at 1080 × 2340. The provider, action, preset and files were entered through the app's own screens by a script that taps and types and Android's file picker.

| | |
| --- | --- |
| A new action with its own model | ![New text action](screenshots/ai-presets/tablet-action-editor.png) |
| The action in the palette | ![Friendlier in the palette](screenshots/ai-presets/tablet-palette-action.png) |
| Before and after | ![Before and after side by side](screenshots/ai-presets/tablet-compare.png) |
| Choosing a preset | ![Preset menu in an empty chat](screenshots/ai-presets/tablet-preset-menu.png) |
| A chat that started with a preset | ![Chat with Trip planner](screenshots/ai-presets/tablet-preset-chat.png) |
| What will be sent | ![Image and text file above the message box](screenshots/ai-presets/tablet-attached.png) |
| The reply | ![Reply with the attached file names](screenshots/ai-presets/tablet-attached-answer.png) |
| Reasoning effort | ![Effort levels in AI settings](screenshots/ai-presets/tablet-effort.png) |
| Backup category | ![Backup and restore](screenshots/ai-presets/tablet-backup.png) |
| Phone | ![Before and after on a phone](screenshots/ai-presets/phone-compare.png) |
| Phone, 200% font | ![Before and after with large text](screenshots/ai-presets/phone200-compare.png) |

### PDF files

These pictures show build `739368dd`, and `3c2438ed` for "before", on the same kinds of emulator. The PDF was made for the test and chosen in Android's file picker. A script wrote the provider settings and the light or dark setting into the debug app. The reply comes from a mock server, so how well a real model reads a PDF is not checked.

| | Before: the picker doesn't allow PDF files | After |
| --- | --- | --- |
| Tablet, light | ![PDF greyed out in the picker](screenshots/ai-documents-search/before-tablet-light-pdf-refused.png) | ![PDF attached, with pages and size](screenshots/ai-documents-search/after-tablet-light-pdf-attached.png) |
| Tablet, dark | ![PDF greyed out in the picker, dark](screenshots/ai-documents-search/before-tablet-dark-pdf-refused.png) | ![PDF attached, dark](screenshots/ai-documents-search/after-tablet-dark-pdf-attached.png) |
| Phone, light | ![PDF greyed out in the picker on a phone](screenshots/ai-documents-search/before-phone-light-pdf-refused.png) | ![PDF attached on a phone](screenshots/ai-documents-search/after-phone-light-pdf-attached.png) |
| Phone, dark | ![PDF greyed out in the picker on a dark phone](screenshots/ai-documents-search/before-phone-dark-pdf-refused.png) | ![PDF attached on a dark phone](screenshots/ai-documents-search/after-phone-dark-pdf-attached.png) |

| | |
| --- | --- |
| The reply keeps only the file's name | ![Mock reply about the PDF](screenshots/ai-documents-search/after-tablet-light-pdf-answer.png) |
| A provider that takes no PDF files | ![Droidcast says which providers take PDF files](screenshots/ai-documents-search/after-tablet-light-pdf-unsupported.png) |
| Phone, 200% font | ![PDF attached with large text](screenshots/ai-documents-search/after-phone200-light-pdf-attached.png) |
| A preset that starts with web search | ![Web search switch in a new preset](screenshots/ai-documents-search/after-tablet-light-preset.png) |
| A preset, phone, 200% font | ![Web search switch with large text](screenshots/ai-documents-search/after-phone200-light-preset.png) |
