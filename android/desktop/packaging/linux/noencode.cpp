// What the decoder's code still names of the encoders that are left out. The two types are asked about (dynamic_cast), never made.
#include <cstdlib>
class CodechalEncoderState { public: virtual ~CodechalEncoderState(); };
CodechalEncoderState::~CodechalEncoderState() {}
namespace encode { class EncodeScalabilityOption { public: virtual ~EncodeScalabilityOption(); }; EncodeScalabilityOption::~EncodeScalabilityOption() {} }
extern "C" void none() { abort(); }
#define NONE(name) extern "C" void name() __attribute__((alias("none")));
NONE(_ZN6encode27EncodeScalabilitySinglePipeC1EPvP12MediaContexth)
NONE(_ZN6encode26EncodeScalabilityMultiPipeC1EPvP12MediaContexth)
