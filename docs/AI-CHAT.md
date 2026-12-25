# AI chat and text actions

Optional chat and text actions with a provider you choose. Tracked in [#18](https://github.com/moikdev/droidcast/issues/18) and [#19](https://github.com/moikdev/droidcast/issues/19).

AI is off until you add a provider. Until then the palette shows one command, **Set up AI**, and Android's text selection menu has no AI entry.

## Set up

Run **Set up AI**, or open Settings → AI.

| Provider | Format | Address |
| --- | --- | --- |
| OpenAI | Chat Completions | `https://api.openai.com/v1` |
| Anthropic | Messages, version `2026-10-21` | `https://api.anthropic.com` |
| Gemini | Chat Completions | `https://generativelanguage.googleapis.com/v1beta/openai` |
| OpenRouter | Chat Completions | `https://openrouter.ai/api/v1` |
| Other | Chat Completions | Your own |

- Every address can be edited. A base address and a full endpoint both work.
- No model list is built in. **Choose from the provider's list…** asks the provider, and you can always type a model name.
- Addresses must use `https://`. The one exception is a server on this device (`localhost` or `127.0.0.1`), and only after you tick the box that allows it. This is the same limit as Tinycast. Android itself blocks unencrypted traffic to every other host. A server elsewhere on your network needs HTTPS.

## What is sent, and when

Nothing is sent until you press **Send**, run a text action, ask for the model list, or allow an extension to use AI.

- Chat sends your message and earlier turns of the same chat, up to about 100,000 bytes, dropping the oldest first. Partial and failed replies are never sent back. Droidcast adds no hidden instructions to a chat. Your own [custom instructions, preset and attached files](AI-PRESETS.md) are sent when you use them.
- A text action sends the text and a short instruction for that action.
- An extension you allowed sends the text it chooses, whenever it runs. [AI for extensions](EXTENSION-AI.md) says how to allow and stop that.
- Requests go straight to the address you set. Redirects are not followed.

## Your API key

- Encrypted with an AES key held in the Android Keystore, and stored in app-private storage.
- Tied to the address you entered it for. A different provider or address needs its own key.
- Never shown again, and removed from any error text before it is displayed or saved.
- While you are entering a key, Android blocks screenshots and recordings of that window.
- **Remove provider and key…** deletes the key and turns AI off. Saved chats stay until you delete them.

## Chat

Run **AI chat**. Replies stream in and can be stopped, retried and copied. If you scroll up, the text you are reading stays in place while the reply grows. **Try again** removes the last reply before asking again, so the old one is gone even if the new one fails. Enter sends and Shift+Enter adds a line on a hardware keyboard. A reply continues through rotation and while the palette is closed. If Android ends the app, the reply keeps the text saved so far and is marked as interrupted. A message you were still writing is kept too, in app-private storage, until you send or clear it.

A reply with thousands of list items or other parts is shown as plain text, without formatting. A very long formatted reply can make the app pause for about a second when it finishes.

Pictures in a reply are shown as text. Loading one would contact an address chosen by the model.

**Saved AI chats** searches titles and messages, and deletes one chat or all of them.

## Text actions

**Fix grammar**, **Rewrite text**, **Translate text** and **Summarize text** work on text that you:

- type or paste in the palette,
- share to Droidcast, or select and open with Droidcast, then choose **Fix, rewrite, translate or summarize…**,
- select in another app, then choose **Edit with AI** from Android's selection menu.

**Replace selection** appears only when Android opened the action from an editable selection. A summary, a partial reply or a reply cut off by a length limit can only be copied. Spaces and line breaks around the selection are kept.

## Limits

| Item | Limit |
| --- | --- |
| One message or text action | 32,768 characters |
| One reply | 200,000 characters |
| One chat | 400 messages |
| Saved chats | 500; the oldest is deleted when a new one is added |
| No data from the provider | 90 seconds |
| Whole reply | 15 minutes |
| Loading the model list | 30 seconds, and you can stop it |

## Backups

Chats, provider settings and keys are not in Droidcast backups. The [prompts, presets and instructions](AI-PRESETS.md#backups) you write are. Tinycast leaves them out too: a backup is a readable file, and chats often hold private text. Android's own backup is off for the whole app.

## Not implemented

- Tinycast's Apple Intelligence and installed command-line providers, web search, pinned chats, retention settings and suggested replies.
- Chat titles come from your first message. Tinycast asks the model for one.
- Limits of custom actions, presets and attachments are listed in [Your own AI actions, presets and attachments](AI-PRESETS.md).
- Translation uses your AI provider. Tinycast uses Apple's on-device translator.
- Anthropic keys that cover a whole organization need a workspace header that Droidcast does not send. Use a key for one workspace.

## Verified on Android

Real app captures from API 36 tablet emulators, debug builds of `a938a9f` and `d6afa5d` (the selection captures and the 200% text action). Phone captures use the same emulators at 1080×2340 and 420 dpi.

Every reply below came from a mock server on the development computer, reached through `127.0.0.1`. No real provider was contacted, and no real API key was used.

| Off until set up | Set up | Choose a model |
| --- | --- | --- |
| ![The palette offers only Set up AI](screenshots/ai-chat/tablet-off.png) | ![Setup says what is sent and where](screenshots/ai-chat/tablet-setup.png) | ![Models listed by the mock server](screenshots/ai-chat/tablet-models.png) |

| Streaming | Finished reply | Stopped |
| --- | --- | --- |
| ![Reply streaming with Stop](screenshots/ai-chat/tablet-streaming.png) | ![Finished mock reply](screenshots/ai-chat/tablet-chat.png) | ![Stopped reply with Try again](screenshots/ai-chat/tablet-stopped.png) |

| Saved chats | Phone, provider unreachable | Phone, 200% font |
| --- | --- | --- |
| ![Saved chats](screenshots/ai-chat/tablet-saved.png) | ![Connection error with Try again](screenshots/ai-chat/phone-offline.png) | ![Chat at 200%](screenshots/ai-chat/phone200-chat.png) |

| Fix grammar | Translate | Phone, 200% font |
| --- | --- | --- |
| ![Mock grammar fix](screenshots/ai-chat/tablet-action-fixed.png) | ![Mock translation](screenshots/ai-chat/tablet-action-translate.png) | ![Mock grammar fix at 200%](screenshots/ai-chat/phone200-action-fixed.png) |

Replacing a selection in another app, here the search field in Android Settings. The mock server answers every grammar fix with the same sentence.

| Edit with AI | Result | Replaced |
| --- | --- | --- |
| ![Edit with AI in the selection menu](screenshots/ai-chat/tablet-selection.png) | ![Result with Replace selection](screenshots/ai-chat/tablet-replace.png) | ![Text replaced in Settings](screenshots/ai-chat/tablet-replaced.png) |
