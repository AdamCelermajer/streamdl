//! How fast a download is, for the eye: calm, and never faster than what comes.

use std::collections::VecDeque;
use std::time::{Duration, Instant};

/// The speed is the average over this long...
const WINDOW: Duration = Duration::from_secs(10);
/// ...once there is this much to go by.
const FIRST: Duration = Duration::from_secs(1);
/// Nothing for this long: the speed is 0...
const NOTHING: Duration = Duration::from_secs(3);
/// ...and after this long it is said.
const SAY_NOTHING: Duration = Duration::from_secs(6);
/// The time left goes by an average over about this long (seconds), and is corrected this slowly.
const LONG: f64 = 30.0;
const CORRECTED_IN: f64 = 10.0;

#[derive(Default)]
pub struct Pace {
    /// (time, bytes there are)
    samples: VecDeque<(Instant, u64)>,
    /// When the last byte came.
    came_at: Option<Instant>,
    /// Bytes a second in the long run.
    long: Option<f64>,
    /// Seconds left, as last said.
    left: Option<f64>,
}

impl Pace {
    /// It does not download any more, or from another place in the file: nothing is known.
    pub fn clear(&mut self) {
        *self = Pace::default();
    }

    /// There are `bytes` of `total` now.
    pub fn look(&mut self, now: Instant, bytes: u64, total: Option<u64>) {
        let Some(&(before, had)) = self.samples.back() else {
            self.samples.push_back((now, bytes));
            self.came_at = Some(now);
            return;
        };
        let dt = now.duration_since(before).as_secs_f64();
        if dt <= 0.0 {
            return;
        }
        if bytes < had {
            return self.clear();
        }
        if bytes > had {
            self.came_at = Some(now);
        }
        self.samples.push_back((now, bytes));
        while self.samples.get(1).is_some_and(|(t, _)| now.duration_since(*t) >= WINDOW) {
            self.samples.pop_front();
        }
        let Some(average) = self.average() else { return };
        let long = self.long.unwrap_or(average);
        let long = long + ((bytes - had) as f64 / dt - long) * (dt / LONG).min(1.0);
        self.long = Some(long);
        self.left = total.filter(|_| long >= 1.0).map(|total| {
            let right = total.saturating_sub(bytes) as f64 / long;
            let said = self.left.map_or(right, |left| (left - dt).max(0.0));
            said + (right - said) * (dt / CORRECTED_IN).min(1.0)
        });
    }

    fn average(&self) -> Option<f64> {
        let ((t0, b0), (t1, b1)) = (self.samples.front()?, self.samples.back()?);
        let dt = t1.duration_since(*t0);
        (dt >= FIRST).then(|| (b1 - b0) as f64 / dt.as_secs_f64())
    }

    fn silent(&self) -> Duration {
        self.samples.back().zip(self.came_at).map_or(Duration::ZERO, |((now, _), came)| now.duration_since(came))
    }

    /// Bytes a second. 0 when nothing comes.
    pub fn speed(&self) -> u64 {
        if self.silent() >= NOTHING { 0 } else { self.average().unwrap_or(0.0) as u64 }
    }

    /// Nothing has come for some seconds.
    pub fn stands(&self) -> bool {
        self.silent() >= SAY_NOTHING
    }

    /// Seconds left. None: not known, or nothing comes.
    pub fn left(&self) -> Option<i64> {
        self.left.filter(|_| self.speed() > 0).map(|s| s.ceil().max(1.0) as i64)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Looks four times a second at a line that brings `rate(second)` bytes a second.
    fn run(secs: u64, total: u64, rate: impl Fn(f64) -> f64) -> Vec<(f64, u64, Option<i64>, bool)> {
        let (begun, mut pace, mut bytes) = (Instant::now(), Pace::default(), 0.0);
        let mut said = Vec::new();
        for n in 0..secs * 4 {
            let t = n as f64 / 4.0;
            pace.look(begun + Duration::from_secs_f64(t), bytes as u64, Some(total));
            said.push((t, pace.speed(), pace.left(), pace.stands()));
            bytes += rate(t) / 4.0;
        }
        said
    }

    #[test]
    fn a_line_that_goes_up_and_down_is_shown_calmly() {
        // Half a second of 10 MB/s, two and a half of 0.5 MB/s.
        let said = run(60, 2_200_000_000, |t| if t % 3.0 < 0.5 { 10e6 } else { 0.5e6 });
        let after: Vec<u64> = said.iter().filter(|s| s.0 > 12.0).map(|s| s.1).collect();
        let (least, most) = (*after.iter().min().unwrap(), *after.iter().max().unwrap());
        assert!(least > 1_600_000 && most < 2_700_000, "{least} to {most}");
    }

    #[test]
    fn the_time_left_does_not_jump() {
        let said = run(80, 400_000_000, |t| if (t / 8.0) as u64 % 2 == 0 { 6e6 } else { 2e6 });
        let left: Vec<i64> = said.iter().filter(|s| s.0 > 5.0).filter_map(|s| s.2).collect();
        assert!(left.len() > 250);
        for pair in left.windows(2) {
            assert!((pair[1] - pair[0]).abs() <= 1 + pair[0] / 20, "{pair:?}");
        }
        // It gets there: the truth in the end, not only something calm.
        let (t, _, last, _) = *said.last().unwrap();
        let right = (400e6 - 4e6 * t) / 4e6;
        assert!((last.unwrap() as f64 - right).abs() < 10.0, "{last:?} of {right}");
    }

    #[test]
    fn nothing_is_shown_as_nothing() {
        let said = run(40, 1_000_000_000, |t| if (10.0..25.0).contains(&t) { 0.0 } else { 3e6 });
        let at = |t: f64| *said.iter().find(|s| s.0 >= t).unwrap();
        assert!(at(9.0).1 > 2_900_000 && !at(9.0).3);
        assert_eq!((at(14.0).1, at(14.0).2, at(14.0).3), (0, None, false));
        assert!(at(17.0).3);
        assert!(at(26.0).1 > 0 && !at(26.0).3);
    }
}
