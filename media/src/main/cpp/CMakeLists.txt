cmake_minimum_required(VERSION 3.18)
project(grovefp C CXX)
set(CMAKE_CXX_STANDARD 11)
set(CP ${CMAKE_CURRENT_SOURCE_DIR}/chromaprint)
add_library(grovefp SHARED
    fp.cpp
    ${CP}/chromaprint.cpp ${CP}/audio_processor.cpp ${CP}/chroma.cpp ${CP}/chroma_resampler.cpp ${CP}/chroma_filter.cpp
    ${CP}/spectrum.cpp ${CP}/fft.cpp ${CP}/fft_lib_kissfft.cpp ${CP}/fingerprinter.cpp ${CP}/image_builder.cpp ${CP}/simhash.cpp
    ${CP}/silence_remover.cpp ${CP}/fingerprint_calculator.cpp ${CP}/fingerprint_compressor.cpp ${CP}/fingerprint_decompressor.cpp
    ${CP}/fingerprinter_configuration.cpp ${CP}/fingerprint_matcher.cpp ${CP}/utils/base64.cpp ${CP}/avresample/resample2.c
    ${CP}/kissfft/kiss_fft.c ${CP}/kissfft/tools/kiss_fftr.c)
target_include_directories(grovefp PRIVATE ${CP} ${CP}/kissfft ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_definitions(grovefp PRIVATE HAVE_CONFIG_H CHROMAPRINT_NODLL kiss_fft_scalar=float)
target_compile_options(grovefp PRIVATE -O2 -fvisibility=hidden)
target_link_libraries(grovefp m)
