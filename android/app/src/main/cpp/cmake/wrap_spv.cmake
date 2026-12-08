file(READ "${SRC_INC}" SPV_WORDS)
file(WRITE "${OUT_HDR}" "#pragma once\n#include <cstdint>\ninline constexpr uint32_t ${VAR_NAME}[] = ${SPV_WORDS};\n")
