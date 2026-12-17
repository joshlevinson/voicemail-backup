package app.voicemailbackup

/** One line describing a whole run. */
fun summary(run: Run, active: Boolean): String {
    val uploaded = run.results.count { it.drive == DriveResult.UPLOADED }
    val deleted = run.results.count { it.phone == PhoneResult.DELETED }
    val problems = run.results.count { it.error != null }
    val parts = buildList {
        if (uploaded > 0) add("$uploaded uploaded")
        if (deleted > 0) add("$deleted deleted from phone")
        if (problems > 0) add(if (problems == 1) "1 problem" else "$problems problems")
    }
    return when {
        parts.isNotEmpty() -> parts.joinToString(", ")
        active -> "Running now"
        run.problem != null || !run.finished -> "Did not finish"
        run.results.isEmpty() -> "No voicemails on the phone"
        else -> "Nothing new to upload"
    }
}

fun problem(run: Run, active: Boolean): String? =
    run.problem ?: if (!run.finished && !active) "This run was interrupted. The next run picks up where it stopped." else null

fun driveText(r: FileResult) = when (r.drive) {
    DriveResult.UPLOADED -> "Uploaded"
    DriveResult.ALREADY_THERE -> "Already in Drive"
    DriveResult.NO_AUDIO_YET -> "Not uploaded: the phone hasn't downloaded the audio yet"
    DriveResult.FAILED -> "Not uploaded"
}

fun phoneText(r: FileResult) = when (r.phone) {
    PhoneResult.DELETED -> "Deleted from phone"
    PhoneResult.KEPT -> "Still on phone"
    PhoneResult.KEPT_UNPLAYED -> "Still on phone because you haven't played it"
    PhoneResult.DELETE_FAILED -> "Could not delete from phone"
}

fun lengthText(seconds: Long) = "%d:%02d".format(seconds / 60, seconds % 60)

fun intervalText(hours: Int) = when (hours) {
    24 -> "every day"
    168 -> "every week"
    else -> "every $hours hours"
}
