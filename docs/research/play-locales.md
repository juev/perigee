# Choosing the next interface languages

Perigee already has English, Russian and Simplified Chinese. For [#279](https://github.com/juev/perigee/issues/279), choose a first batch from public Google Play data rather than from worldwide speaker counts. The result is **Hindi, Brazilian Portuguese, Indonesian and Spanish**.

## Market evidence

Google says category-level install shares by language are available in the Play Console translation flow and that app-specific recommendations depend on having enough data.[2][3] The public pages document how to find that information; they do not publish a global ranking by app or device language. We did not use private Console data or estimates for the Books & Reference category specifically.

Compare two public, all-category **Google Play** country tables (not their combined-store tables). AppTweak covers November 2024 through November 2025; FoxData covers January through December 2025. The figures below are estimated downloads, not unique users. Use the exact AppTweak table: its introductory Android paragraph and FAQ disagree with the table.[1][5]

| Market | AppTweak rank / downloads [1] | FoxData rank / downloads [5] | Interface decision |
|---|---:|---:|---|
| India | 1 / 18 B | 1 / 26.2 B | Add Hindi (`hi`) |
| Brazil | 2 / 7.7 B | 2 / 10.0 B | Add Brazilian Portuguese (`pt-BR`) |
| United States | 3 / 5.8 B | 5 / 5.2 B | English (`en`) already available |
| Indonesia | 4 / 5.7 B | 4 / 7.4 B | Add Indonesian (`id`) |
| Mexico | 5 / 3.8 B | 6 / 4.5 B | Add Spanish (`es`), using Latin American wording |
| Philippines | 6 / 2.6 B | 10 / 2.8 B | Defer |
| Japan | Outside top 10 | 3 / 9.8 B | Defer; the sources disagree on its rank |

Use AppTweak's first five markets as the shortlist and check sensitivity against FoxData. All five also appear in FoxData's top six. Choosing strictly the overlap of the two top fives would drop Mexico for one place of rank uncertainty; adding Japan as well would depend on a high estimate from just one vendor. This is a bounded rollout choice, not evidence that Spanish is more widely used on Google Play than Japanese. Do not sum or average the two vendors' volumes.[1][5]

A market is not a UI locale: India alone has many language communities. The 2011 Language Atlas reports 43.63% under Hindi as a mother tongue; that justifies considering it, not assigning India's download volume to it. English remains the fallback and its existing translation is unchanged.[6]

## Translation checks

The four locales cover all translatable app-owned string and plural resources. CLDR lists `one`, `many` and `other` for Spanish and Brazilian Portuguese, `one` and `other` for Hindi, and only `other` for Indonesian.[4] The Indonesian resources use `values-in`; the Android app-language list advertises `id`.

Run `python3 -m unittest discover -s .github/scripts -p test_interface_locales.py` for the source resource inventory, formats and plural categories. The Android `InterfaceLocaleTest` checks resource resolution, including Mexican and Latin American Spanish and existing fallback. Runtime checks on a device, including the Android App languages picker and clipping at large text sizes, and native-speaker review are separate from those checks. This change does not translate the store listing, change book rendering or change speech voices.

## Sources

[1] https://www.apptweak.com/en/reports/app-downloads-by-country — AppTweak: App downloads data by country, 2025
[2] https://support.google.com/googleplay/android-developer/answer/9844778?hl=en — Google Play Console Help: Translate and localize your app
[3] https://support.google.com/l10n/answer/6360015?hl=en — Google Localization Help: Which languages should I translate into?
[4] https://www.unicode.org/cldr/charts/48/supplemental/language_plural_rules.html — Unicode CLDR 48: Language plural rules
[5] https://foxdata.com/en/blogs/app-downloads-by-country-2025-top-markets-on-app-store-google-play — FoxData: App downloads by country, 2025
[6] https://ruralindiaonline.org/library/resource/language-atlas-of-india-2011 — People’s Archive of Rural India: Language Atlas of India, 2011
