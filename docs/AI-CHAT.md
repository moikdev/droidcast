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

- Chat sends your message and earlier turns of the same chat, up to about 100,000 bytes, dropping the oldest first. Partial and failed replies are never sent back. Your own [custom instructions, preset and attached files](AI-PRESETS.md) are sent when you use them.
- While [suggested replies](#suggested-replies) are on, each message also carries a short instruction that asks the model for them. It is the only instruction of its own that Droidcast adds to a chat.
- After a chat's first reply, one more request asks for [its title](#chat-titles).
- With [web search](#web-search) on, the provider can also send words from the chat to a web search. It is off until you turn it on.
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

The pencil button [renames a chat](#chat-titles). The pin button keeps a chat in its own section at the top. Pinned chats are not deleted when the limit of 500 is reached, and **Delete all chats…** keeps them. The trash button still deletes one, after asking. Pins are saved on this device only.

## Suggested replies

A reply can end with up to six short answers, shown as buttons under the last reply. Choosing one sends it as your next message, exactly as the button shows it. What you were writing, and files you attached, stay for later.

- **Suggested replies** in Settings → AI is on until you turn it off, as in Tinycast. While it is on, this text goes with each message, before your own instructions:

  > To offer a choice of a few next steps, end with a block that opens with \`\`\`choices and closes with \`\`\`, one short option per line; each becomes a button that answers for the user.

- When it is off, nothing is asked and no buttons are shown.
- Droidcast finds the options the way Tinycast does: a `choices` block, or a line that says "choices" with nothing but a list after it. An option over 160 characters is left out. Older replies lose their buttons.
- An option is only text. Characters that draw nothing or change the order of others are taken out first, long gaps become one space, and the button always shows the whole option. An option that starts with `@` and the name of an [MCP server](MCP.md) limits that message to the server, as it does when you type it.
- **Copy** leaves the options out. The saved chat keeps them, and they go back to the model with the rest of the reply.

## Chat titles

A new chat is named after your first message. After its first finished reply, Droidcast sends **one more request to the provider**, which can cost a little, and shows the short title it gets back. The request holds up to 800 characters each of your message and the reply, and goes to the model of the chat, without files, tools, web search or your own instructions. If it fails or takes longer than a minute, your first message stays the title and Droidcast doesn't ask again for later messages.

The pencil button in **Saved AI chats** renames a chat. A name you chose is never replaced. Leave it empty to go back to the automatic title.

Tinycast asks as soon as the first message is sent, and again after each reply until it has a title.

## Which chat opens, and how long chats stay

Settings → AI, under **Chats**. The choices and defaults are Tinycast's.

| Setting | Choices | Default |
| --- | --- | --- |
| AI chat opens | The last chat, a new chat | The last chat |
| Start a new chat after | 2, 5, 10 or 30 minutes, never | 5 minutes |
| Keep chats for | 7 days, 30 days, 3 months, forever | Forever |

- The first two apply when you run **AI chat**. Opening a saved chat, or sharing to Droidcast, isn't affected. A reply that is still arriving, an unsent message and attached files always stay. The time counts from the last message in the chat, so an old chat you only read counts as old.
- If Android ends the app, Droidcast brings back a chat that was used in the last ten minutes. The next time you run **AI chat**, your choice applies again.
- **Keep chats for** deletes nothing until you choose a time. If chats are already older than that, Droidcast says how many it will delete, and you can still keep them.
- Pinned chats and the open chat are never deleted this way. An old chat that you unpin is deleted the next time.
- Chats that become too old later are deleted without a question when Droidcast starts, and when you open AI chat or your saved chats. There is no timer. The age comes from the device's clock, so a clock that is far ahead makes chats look old.
- Nothing is deleted while no provider is set up. **Remove provider and key…** puts these settings back to their defaults, so setting up AI again never deletes chats by itself.

## Web search

**Web search** above the message box lets the model search the web for its next replies in this chat. As in Tinycast, the provider runs the search itself. Droidcast never contacts a search engine.

- Off for every new chat. It is on only if you turn it on in the chat, or pick a [preset](AI-PRESETS.md#chat-presets-and-custom-instructions) you made with it on. The chat remembers the choice.
- While it is on, a line says that the provider can send words from the chat to a web search. The model decides when to search and what to search for, using anything in the chat, including attached files.
- A reply lists each search with its words, and whether it finished, failed or was stopped. This list is saved with the chat.
- The pages a reply links to are listed under **Sources**, up to eight, always with the full address of the site. An address in another alphabet is shown in its coded form, such as `xn--…`, so that it can't pass for another site. Nothing is loaded from a page until you open it in your browser. The titles and links come from the model and the provider, so check a site before you trust it.
- Providers charge extra for searches. Anthropic and OpenRouter are told to stop after 5 searches in one request, but OpenRouter says that some models ignore this. OpenAI is not given a limit. A reply that uses MCP tools can make several requests.
- Turning it on or off during a reply applies to the next one. Text actions never search.

The button is hidden where no search tool is known to work: Gemini, Other, and any address that isn't the provider's own. A server on this device counts as the provider you set it up as.

| Provider | Request with search on |
| --- | --- |
| OpenAI | `web_search` in the [Responses API](https://developers.openai.com/api/docs/guides/tools-web-search), with `store: false`. Chats without search stay on Chat Completions. No location is sent. |
| Anthropic | [`web_search_20250305`](https://platform.claude.com/docs/en/agents-and-tools/tool-use/web-search-tool) in Messages |
| OpenRouter | [`openrouter:web_search`](https://openrouter.ai/docs/guides/features/server-tools/web-search) in its Responses API |

If the provider pauses a long search, the reply ends with a note and you can ask it to continue.

## Text actions

**Fix grammar**, **Rewrite text**, **Translate text** and **Summarize text** work on text that you:

- type or paste in the palette,
- share to Droidcast, or select and open with Droidcast, then choose **Fix, rewrite, translate or summarize…**,
- select in another app, then choose **Edit with AI** from Android's selection menu. Android 8.0 shows no text actions there: use **Share** and choose Droidcast.

**Replace selection** appears only when Android opened the action from an editable selection. A summary, a partial reply or a reply cut off by a length limit can only be copied. Spaces and line breaks around the selection are kept.

## Limits

| Item | Limit |
| --- | --- |
| One message or text action | 32,768 characters |
| One reply | 200,000 characters |
| One chat | 400 messages |
| Saved chats | 500, not counting pinned ones; the oldest is deleted when a new one is added |
| No data from the provider | 90 seconds |
| Whole reply | 15 minutes |
| Loading the model list | 30 seconds, and you can stop it |

## Backups

Chats, the settings for chats, provider settings and keys are not in Droidcast backups. The [prompts, presets and instructions](AI-PRESETS.md#backups) you write are. Tinycast leaves them out too: a backup is a readable file, and chats often hold private text. Android's own backup is off for the whole app.

## Not implemented

- Tinycast's Apple Intelligence and installed command-line providers.
- Tinycast's own description of itself, which it sends with every message.
- Renaming a chat from its own page, and copying or exporting a whole chat.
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

### Web search and pinned chats

Real app captures from API 36 tablet emulators, a debug build of `739368dd`, and `3c2438ed` for the "before" pictures. The phone pictures use the same emulators at 1080×2340 and 420 dpi.

No real provider was contacted and no real search was made. Every reply, search and source comes from a mock server on the development computer, reached through `127.0.0.1`. The request formats were compared with the providers' documentation linked above, and unit tests hold them. How a real model searches, and what it costs, is not checked.

A script wrote the provider settings and the light or dark setting into the debug app. It did everything else by tapping and typing in the app's own screens.

| | Before | After |
| --- | --- | --- |
| Tablet, light | ![Chat without a web search button](screenshots/ai-documents-search/before-tablet-light-chat.png) | ![Web search on, with the line that says what can leave](screenshots/ai-documents-search/after-tablet-light-search-on.png) |
| Tablet, dark | ![Chat without a web search button, dark](screenshots/ai-documents-search/before-tablet-dark-chat.png) | ![Web search on, dark](screenshots/ai-documents-search/after-tablet-dark-search-on.png) |
| Phone, light | ![Chat without a web search button on a phone](screenshots/ai-documents-search/before-phone-light-chat.png) | ![Web search on, on a phone](screenshots/ai-documents-search/after-phone-light-search-on.png) |
| Phone, dark | ![Chat without a web search button on a dark phone](screenshots/ai-documents-search/before-phone-dark-chat.png) | ![Web search on, on a dark phone](screenshots/ai-documents-search/after-phone-dark-search-on.png) |

| Searching | Sources | Sources, dark | Phone, 200% font |
| --- | --- | --- | --- |
| ![Searching the web, with Stop](screenshots/ai-documents-search/after-phone-light-searching.png) | ![Mock answer with its search and two sources](screenshots/ai-documents-search/after-tablet-light-search-sources.png) | ![Mock answer with its sources, dark](screenshots/ai-documents-search/after-tablet-dark-search-sources.png) | ![Sources with large text](screenshots/ai-documents-search/after-phone200-light-search-sources.png) |

| Saved chats | Before | After |
| --- | --- | --- |
| Tablet, light | ![Saved chats in one list](screenshots/ai-documents-search/before-tablet-light-saved.png) | ![Pinned and other chats](screenshots/ai-documents-search/after-tablet-light-saved.png) |
| Tablet, dark | ![Saved chats in one list, dark](screenshots/ai-documents-search/before-tablet-dark-saved.png) | ![Pinned and other chats, dark](screenshots/ai-documents-search/after-tablet-dark-saved.png) |
| Phone, light | ![Saved chats in one list on a phone](screenshots/ai-documents-search/before-phone-light-saved.png) | ![Pinned and other chats on a phone](screenshots/ai-documents-search/after-phone-light-saved.png) |
| Phone, dark | ![Saved chats in one list on a dark phone](screenshots/ai-documents-search/before-phone-dark-saved.png) | ![Pinned and other chats on a dark phone](screenshots/ai-documents-search/after-phone-dark-saved.png) |

![Delete all asks about every chat that isn't pinned](screenshots/ai-documents-search/after-tablet-light-delete-all.png)

### Suggested replies, titles and chat settings

Real app captures from API 36 tablet emulators, a debug build of `9c51d2227`, and `fb6f1ea97` for the "before" pictures. The phone pictures use the same emulators at 1080×2340 and 420 dpi.

No real provider was contacted. A mock server on the development computer sends the same reply with a `choices` block to both builds, and the titles. How often a real model offers replies, and how good its titles are, is not checked.

A script wrote the provider settings and the light or dark setting into the debug app. It also made two of the three chats 40 days older in the app's database, so that there was something to delete. It did everything else by tapping and typing in the app's own screens.

| Reply with options | Before | After |
| --- | --- | --- |
| Tablet, light | ![Reply that shows the options as a code block](screenshots/ai-chat-extras/before-tablet-light-choices.png) | ![Reply with three buttons under it](screenshots/ai-chat-extras/after-tablet-light-choices.png) |
| Tablet, dark | ![Reply that shows the options as a code block, dark](screenshots/ai-chat-extras/before-tablet-dark-choices.png) | ![Reply with three buttons under it, dark](screenshots/ai-chat-extras/after-tablet-dark-choices.png) |
| Phone, light | ![Reply that shows the options as a code block on a phone](screenshots/ai-chat-extras/before-phone-light-choices.png) | ![Reply with three buttons under it on a phone](screenshots/ai-chat-extras/after-phone-light-choices.png) |
| Phone, dark | ![Reply that shows the options as a code block on a dark phone](screenshots/ai-chat-extras/before-phone-dark-choices.png) | ![Reply with three buttons under it on a dark phone](screenshots/ai-chat-extras/after-phone-dark-choices.png) |

| Saved chats | Before | After |
| --- | --- | --- |
| Tablet, light | ![Chats named after their first message](screenshots/ai-chat-extras/before-tablet-light-saved.png) | ![Chats with short titles and a rename button](screenshots/ai-chat-extras/after-tablet-light-saved.png) |
| Tablet, dark | ![Chats named after their first message, dark](screenshots/ai-chat-extras/before-tablet-dark-saved.png) | ![Chats with short titles and a rename button, dark](screenshots/ai-chat-extras/after-tablet-dark-saved.png) |
| Phone, light | ![Chats named after their first message on a phone](screenshots/ai-chat-extras/before-phone-light-saved.png) | ![Chats with short titles and a rename button on a phone](screenshots/ai-chat-extras/after-phone-light-saved.png) |
| Phone, dark | ![Chats named after their first message on a dark phone](screenshots/ai-chat-extras/before-phone-dark-saved.png) | ![Chats with short titles and a rename button on a dark phone](screenshots/ai-chat-extras/after-phone-dark-saved.png) |

| Settings → AI | Before | After |
| --- | --- | --- |
| Tablet, light | ![AI settings without chat settings](screenshots/ai-chat-extras/before-tablet-light-settings.png) | ![Suggested replies and which chat opens](screenshots/ai-chat-extras/after-tablet-light-settings.png) |
| Tablet, dark | ![AI settings without chat settings, dark](screenshots/ai-chat-extras/before-tablet-dark-settings.png) | ![Suggested replies and which chat opens, dark](screenshots/ai-chat-extras/after-tablet-dark-settings.png) |
| Phone, light | ![AI settings without chat settings on a phone](screenshots/ai-chat-extras/before-phone-light-settings.png) | ![Suggested replies and which chat opens on a phone](screenshots/ai-chat-extras/after-phone-light-settings.png) |
| Phone, dark | ![AI settings without chat settings on a dark phone](screenshots/ai-chat-extras/before-phone-dark-settings.png) | ![Suggested replies and which chat opens on a dark phone](screenshots/ai-chat-extras/after-phone-dark-settings.png) |

| Before the first message | An option was chosen | Rename |
| --- | --- | --- |
| ![An empty chat says that one more request asks for a title](screenshots/ai-chat-extras/after-tablet-light-empty.png) | ![The chosen option as the next message, and the mock answer](screenshots/ai-chat-extras/after-tablet-light-chosen.png) | ![Rename chat dialog with the keyboard](screenshots/ai-chat-extras/after-tablet-light-rename.png) |

| Keep chats for | Shorter time, phone | Shorter time, tablet | Shorter time, dark |
| --- | --- | --- | --- |
| ![Times to keep chats, with Forever chosen](screenshots/ai-chat-extras/after-phone-light-keep.png) | ![Delete 2 chats now? on a phone](screenshots/ai-chat-extras/after-phone-light-question.png) | ![Delete 2 chats now?](screenshots/ai-chat-extras/after-tablet-light-question.png) | ![Delete 2 chats now? in dark mode](screenshots/ai-chat-extras/after-tablet-dark-question.png) |

| 200% font: options | Saved chats | Rename | Shorter time | After choosing |
| --- | --- | --- | --- | --- |
| ![Options at 200%](screenshots/ai-chat-extras/after-phone200-choices.png) | ![Saved chats at 200%](screenshots/ai-chat-extras/after-phone200-saved.png) | ![Rename chat at 200%](screenshots/ai-chat-extras/after-phone200-rename.png) | ![Delete 2 chats now? at 200%](screenshots/ai-chat-extras/after-phone200-light-question.png) | ![7 days is chosen](screenshots/ai-chat-extras/after-phone200-light-chosen.png) |

| German: settings | German: saved chats, after the two old ones were deleted |
| --- | --- |
| ![Chat settings in German](screenshots/ai-chat-extras/after-phone-de-light-keep.png) | ![One chat left, and how long chats are kept, in German](screenshots/ai-chat-extras/after-phone-de-light-saved.png) |
