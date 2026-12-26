use crate::models::DownloadProgressEvent;
use std::sync::{Arc, Mutex};

#[derive(Debug, Clone, Default)]
pub struct ProgressHub {
    latest: Arc<Mutex<Option<DownloadProgressEvent>>>,
}

impl ProgressHub {
    pub fn new() -> Self {
        Self {
            latest: Arc::new(Mutex::new(None)),
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn emit(
        &self,
        task_id: &str,
        title: &str,
        stage: &str,
        completed: usize,
        total: usize,
        finished: bool,
        error: Option<String>,
    ) {
        self.emit_with_speed(task_id, title, stage, completed, total, 0.0, finished, error);
    }

    #[allow(clippy::too_many_arguments)]
    pub fn emit_with_speed(
        &self,
        task_id: &str,
        title: &str,
        stage: &str,
        completed: usize,
        total: usize,
        speed_mbps: f32,
        finished: bool,
        error: Option<String>,
    ) {
        let percent = if total == 0 {
            if finished { 100.0 } else { 0.0 }
        } else {
            ((completed as f32 / total as f32) * 100.0).clamp(0.0, 100.0)
        };

        if let Ok(mut guard) = self.latest.lock() {
            *guard = Some(DownloadProgressEvent {
                task_id: task_id.to_string(),
                title: title.to_string(),
                stage: stage.to_string(),
                completed,
                total,
                percent,
                speed_mbps,
                finished,
                error,
            });
        }
    }

    pub fn snapshot(&self) -> Option<DownloadProgressEvent> {
        self.latest.lock().ok().and_then(|g| g.clone())
    }

    pub fn clear_if_finished(&self) {
        if let Ok(mut guard) = self.latest.lock() {
            if guard.as_ref().map(|e| e.finished).unwrap_or(false) {
                *guard = None;
            }
        }
    }
}
