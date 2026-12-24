//! What an addon answers is looked through before stremio-core makes anything from it. Its own
//! types can be far larger than the text: every genre of a title becomes a link with a copy of the
//! title's type in it, so an answer of 1 MB (1 KB on the line) took all memory and ended the app,
//! at every start again, because the home board asks the addons by itself.

use std::fmt;

use serde::de::{DeserializeSeed, Deserializer, Error, MapAccess, SeqAccess, Visitor};

/// Values in one answer. (The largest real one seen, a series that runs daily since 1963, has 110 658.)
const MAX_VALUES: usize = 400_000;
/// A genre becomes a link: it counts as this many values.
const GENRE: usize = 5;
const MAX_TYPE: usize = 256;
const MAX_ID: usize = 8 * 1024;

const TOO_MUCH: &str = "more than an addon may answer";

/// Fails if the answer is not JSON, or would become too large. Takes no memory itself.
pub(super) fn check(json: &[u8]) -> Result<(), serde_json::Error> {
    let mut left = MAX_VALUES;
    let mut de = serde_json::Deserializer::from_slice(json);
    Walk { left: &mut left, cost: 1, longest: usize::MAX }.deserialize(&mut de)?;
    de.end()
}

/// One value, with everything in it.
struct Walk<'a> {
    left: &'a mut usize,
    /// What each value counts.
    cost: usize,
    /// The longest text allowed here.
    longest: usize,
}

impl<'de> DeserializeSeed<'de> for Walk<'_> {
    type Value = ();
    fn deserialize<D: Deserializer<'de>>(self, d: D) -> Result<(), D::Error> {
        *self.left = self.left.checked_sub(self.cost).ok_or_else(|| D::Error::custom(TOO_MUCH))?;
        d.deserialize_any(self)
    }
}

impl<'de> Visitor<'de> for Walk<'_> {
    type Value = ();
    fn expecting(&self, f: &mut fmt::Formatter) -> fmt::Result {
        f.write_str("JSON")
    }
    fn visit_bool<E>(self, _: bool) -> Result<(), E> {
        Ok(())
    }
    fn visit_i64<E>(self, _: i64) -> Result<(), E> {
        Ok(())
    }
    fn visit_u64<E>(self, _: u64) -> Result<(), E> {
        Ok(())
    }
    fn visit_f64<E>(self, _: f64) -> Result<(), E> {
        Ok(())
    }
    fn visit_unit<E>(self) -> Result<(), E> {
        Ok(())
    }
    fn visit_str<E: Error>(self, text: &str) -> Result<(), E> {
        if text.len() <= self.longest { Ok(()) } else { Err(E::custom(TOO_MUCH)) }
    }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<(), A::Error> {
        while seq.next_element_seed(Walk { left: self.left, cost: self.cost, longest: self.longest })?.is_some() {}
        Ok(())
    }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while let Some(key) = map.next_key_seed(Key)? {
            let (cost, longest) = match key {
                Field::Type => (1, MAX_TYPE),
                Field::Id => (1, MAX_ID),
                Field::Genres => (GENRE, usize::MAX),
                Field::Other => (1, usize::MAX),
            };
            map.next_value_seed(Walk { left: self.left, cost, longest })?;
        }
        Ok(())
    }
}

enum Field {
    Type,
    Id,
    Genres,
    Other,
}

struct Key;

impl<'de> DeserializeSeed<'de> for Key {
    type Value = Field;
    fn deserialize<D: Deserializer<'de>>(self, d: D) -> Result<Field, D::Error> {
        d.deserialize_str(self)
    }
}

impl Visitor<'_> for Key {
    type Value = Field;
    fn expecting(&self, f: &mut fmt::Formatter) -> fmt::Result {
        f.write_str("a name")
    }
    fn visit_str<E>(self, name: &str) -> Result<Field, E> {
        Ok(match name {
            "type" => Field::Type,
            "id" => Field::Id,
            "genres" | "genre" => Field::Genres,
            _ => Field::Other,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn catalog(kind: &str, genres: usize, titles: usize) -> String {
        let title = format!(r#"{{"id":"tt1","type":"{kind}","name":"x","genres":[{}]}}"#, vec![r#""a""#; genres].join(","));
        format!(r#"{{"metas":[{}]}}"#, vec![title; titles].join(","))
    }

    #[test]
    fn normal_answers_pass() {
        for ok in [&catalog("movie", 5, 5000), r#"{"a":[1,-2,3.5,null,true,"x",{"id":7}]}"#, "[]", "null"] {
            check(ok.as_bytes()).unwrap();
        }
    }

    #[test]
    fn answers_that_would_grow_do_not() {
        assert!(check(catalog(&"t".repeat(300), 1, 1).as_bytes()).is_err());
        assert!(check(catalog("m", 100_000, 1).as_bytes()).is_err());
        assert!(check(catalog("m", 0, 150_000).as_bytes()).is_err());
        assert!(check(catalog("m", 1, 1).replace("tt1", &"i".repeat(9000)).as_bytes()).is_err());
        assert!(check(b"{\"a\":").is_err());
        assert!(check(b"{} x").is_err());
    }
}
