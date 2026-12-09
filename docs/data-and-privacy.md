# ETLab data and privacy

The first-party origin is https://vjec.etlab.app. The public root redirects to /user/login. The authenticated starting routes are /student/timetable, /ktuacademics/student/attendance and /universityexam/student/examresult. The student's actual regular report, dated attendance and result detail routes must be discovered from same-origin page links. A link identifier belongs to that account and is used only during the current sync. The public login was inspected. A signed-out attendance request verified with an Android browser user agent redirected to /user/login. The signed-in pilot on the S23 verified these layouts. The timetable uses weekday rows with a separate placeholder date, and separate special-class and substitution tables. The regular Attendance By Subject link opens a one-student matrix with course codes and credited/held ratios. The dated grid supplies day numbers and selected month and year. Result cards show the exam type and exam month, and their detail tables include earned-credit, SGPA and CGPA footers. The dated grid currently uses the month returned by ETLab on refresh. Course codes are resolved using ETLab names and the public VJEC curriculum. An unresolved code can be linked to a timetable name by the student. That match is stored with the encrypted account snapshot and cleared with it. The app makes no curriculum requests at runtime.

The official WebView handles credential entry. Android CookieManager owns the session. Read-only requests reuse cookies in memory, constrain requests and redirects to the exact HTTPS origin, and avoid HTTP caches. The app never reads the login form's values or asks the student to export session material. Logout and new login clear WebView cookies and storage. A fresh successful login replaces the previous account cache before publishing new data. The previous snapshot remains available after session expiry and is removed at the next established login even if the same student returns.

Parsed records are written atomically in private, backup-excluded app storage and encrypted with an Android Keystore AES key. Raw authenticated HTML, authentication cookies and account identifiers are not serialized in snapshots. Explicit sign-out clears the snapshot and widgets. Device backup and transfer exclude all app state. Screens containing personal records disable screenshots. WebView inspection is disabled in the signed debug pilot. The widget intentionally displays only schedule and attendance summaries.

Sync validates required structures before committing each section. A login page, unexpected redirect, incomplete detail fetch, or malformed numeric value does not overwrite a snapshot. Errors use app-defined messages without response bodies or account URLs. Tests use invented subjects and records.

Firebase Remote Config serves the minimum supported Android version and APK download URL. The SDK uses its own installation identity for these requests. Student data and ETLab authentication stay outside Firebase. Campus Day stores the last validated release policy separately from the student snapshot.

Forecast inputs combine dated recorded periods with the regular totals and a local teaching calendar. Forecasts begin with future periods and exclude recorded slots. If the report cannot establish same-day coverage, projections conservatively begin the following day. The editable S6 calendar is a partial schedule until confirmed. Planner starting points use official cumulative grade points when available and otherwise estimate from published CGPA and completed credits. Unknown future registration weights are editable in the planner.

## Course-name references

- [VJEC B.Tech CSE Semester VI syllabus, 2024 scheme](https://vjec.ac.in/crm/public/uploads/syllabus_pdf/qPawvJz4PoMwsdL2k5Q2YoUIZlRrsT.pdf)
- [Mechanical Engineering curriculum](https://vjec.ac.in/public/files/ME_VJEC.pdf)
- [Electrical and Electronics Engineering curriculum](https://vjec.ac.in/public/files/EEE_VJEC.pdf)
- [Electronics and Communication Engineering curriculum](https://vjec.ac.in/public/files/ECE_VJEC.pdf)
- [Civil Engineering curriculum](https://vjec.ac.in/public/files/CE.pdf)

## Teacher feedback

Feedback uses the current ETLab session and the official survey's form values and session fields. The encrypted snapshot keeps the rating preference, drafts, and submission journal. A verified admission identity links feedback across a renewed session. A snapshot without verified identity stays isolated. Sign-out clears local feedback. The app keeps authenticated HTML and hidden form values in memory and sends feedback only to ETLab.
