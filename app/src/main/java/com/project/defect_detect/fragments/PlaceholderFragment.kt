package com.project.defect_detect.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.project.defect_detect.databinding.FragmentPlaceholderBinding

class PlaceholderFragment : Fragment()
{
    private var _binding: FragmentPlaceholderBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View
    {
        _binding = FragmentPlaceholderBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?)
    {
        super.onViewCreated(view, savedInstanceState)
        val title = requireArguments().getString(ARG_TITLE).orEmpty()
        binding.placeholderTitle.text = title
    }

    override fun onDestroyView()
    {
        _binding = null
        super.onDestroyView()
    }

    companion object
    {
        private const val ARG_TITLE = "arg_title"
        fun newInstance(title: String): PlaceholderFragment
        {
            val fragment = PlaceholderFragment()
            fragment.arguments = Bundle().apply { putString(ARG_TITLE, title) }
            return fragment
        }
    }
}

