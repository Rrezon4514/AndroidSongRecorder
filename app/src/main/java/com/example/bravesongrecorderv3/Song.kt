package com.example.bravesongrecorderv3

data class Song(
    val track: String,
    val name: String,
    val lengthSec: Double,
    val posSec: Double,
    val playing: Boolean
)
