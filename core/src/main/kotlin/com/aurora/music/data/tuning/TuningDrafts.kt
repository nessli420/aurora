package com.aurora.music.data.tuning

/** unsaved edits of tuning projects, kept outside the page so that they outlive it */
class TuningDrafts {
    data class Draft(val project: TuningProject, val history: List<TuningProject>)

    private val drafts = HashMap<String, Draft>()

    // a page that is left while it saves can't forget its edits any more, so those that arrived don't count
    @Synchronized operator fun get(saved: TuningProject): Draft? =
        drafts[saved.id]?.takeIf { it.project.copy(updatedAtMs = saved.updatedAtMs) != saved }

    @Synchronized fun keep(project: TuningProject, saved: TuningProject, history: List<TuningProject>) {
        if (project == saved) drafts.remove(project.id) else drafts[project.id] = Draft(project, history)
    }

    @Synchronized fun rename(projectId: String, name: String) {
        drafts[projectId]?.let { drafts[projectId] = it.copy(project = it.project.copy(name = name)) }
    }

    @Synchronized fun forget(projectId: String) { drafts.remove(projectId) }
}
