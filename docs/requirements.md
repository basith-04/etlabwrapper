# Campus Day requirements

Campus Day is an Android 12+ pilot for Vimal Jyothi Engineering College CSE. It opens on Today and follows the signed-in ETLab account across all four divisions. Attendance and Results complete the labeled bottom navigation. More contains Surveys & feedback and Settings.

## Acceptance criteria

- Today shows the next scheduled subject, time, period and teacher when known, followed by a date-selectable timeline. The weekly template uses weekday and period, including when ETLab supplies 1970 dates. Dated substitutions and special classes take precedence. Breaks and free periods are excluded from next-class selection. At the start of the last class, next class advances to the next teaching date.
- Past days show recorded attendance and topics. An unrecorded period is never an absence. The campus clock is Asia/Kolkata. The shared bell schedule is 09:00–10:00, 10:00–11:00, 11:10–12:10, 13:00–14:00, 14:00–15:00, and 15:10–16:10 for periods 1–6. Unknown slots retain their period numbers.
- Attendance shows credited and held counts, exact threshold comparisons at 75% and 85%, and portal overall figures when provided. Only the regular report is eligible. Forecasts identify the first viable future date and period, distinguish missing subject mappings and partial schedules, and exclude recorded lessons.
- The simulator previews attendance through a future date while skipping the day, morning, afternoon, or selected periods. It shows current, attend, and skip counts and any threshold changes. Ineligible choices are disabled. Simulations never modify portal records.
- Results show the latest genuine regular result per semester, the highest published cumulative result, and expandable subject grades. The planner uses registered credit weights and shows the immediate, remaining average, and next-with-other-sliders goal answers with caps and estimate labels.
- A combined launcher widget shows the next class and the overall attendance percentage. The two areas open Today and Attendance respectively. It updates at class boundaries as Android permits and clears personal state after sign-out.
- Android stores only necessary account data locally. Sections update independently and keep their last validated values on failure. Expiry offers official sign-in and preserves the prior snapshot until the account boundary is established.

## Teacher feedback

- Today shows an active teacher survey with unfinished feedback, the known count and deadline, and the time ETLab confirmed its status. Completion and expiry remove the shortcut.
- Surveys & feedback follows the student's official ETLab links and identifies each teacher-and-subject assignment independently.
- Quick submit starts with an unset, account-scoped rating. It shows the checked eligible count before an explicit submit action. Required written answers, unsupported fields, modified drafts, and uncertain submissions need review.
- Individual feedback renders the supported original questions and options, supports filling compatible ratings, and validates required fields. The official ETLab form handles unsupported markup.
- Both flows submit only after a student action. Bulk requests run sequentially in the foreground. A refresh confirms each outcome. An unresolved request stays in the local journal until ETLab confirms its status. Stopping or changing accounts prevents new requests from that batch.

## Pilot calendar

Use 23 November 2026 through 3 March 2027 for S6, with 19–27 December, 25 January, and 26 January excluded from the default schedule. Other academic events do not by themselves cancel classes. Settings supports edited term bounds and dated exceptions. Forecast coverage begins as partial until the student confirms it.

[Published VJEC academic calendar](https://vjec.ac.in/crm/public/uploads/downloads/gsEfzDv8Hr8yyInHm1aoBVNT1rDTHC.pdf)

## Delivery

A single Kotlin and Compose app module with a RemoteViews widget, signed debug APK, synthetic regression tests, lint, and physical installation when ADB reports an authorized device. The verified local components are JDK 25.0.4, Android SDK 37.0, Build Tools 36.0.0, Platform Tools 37.0.3, and the Gradle 9.4.1 wrapper distribution. AGP 9.2.1 and core UI dependencies are available in the previous project's cache.

[AGP compatibility](https://developer.android.com/build/releases/agp-9-2-0-release-notes)
